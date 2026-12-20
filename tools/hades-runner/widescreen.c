// Widescreen (Hor+/Vert+) support for Hades on arbitrary display aspect ratios.
// Engine constant patches and SJSON rules follow Hephaistos (MIT):
//   https://github.com/nbusseneau/hephaistos
// The UIData.lua screen replacement and Lua screen-placement snippet follow
// Hades-Any-Aspect-Ratio (Hades_ARFix.cpp, MIT):
//   https://github.com/TLin-Y/SteamAnyAspectRatioMods
#define _GNU_SOURCE
#include "widescreen.h"
#include "ws_rules.h"
#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <limits.h>
#include <math.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

// Defined in probe.c: adds FPSButton and moves ResolutionButton into place.
char *fps_patch_resolution_sjson(const char *source, size_t length, size_t *out_length);

static int active, screen_w, screen_h, virt_w, virt_h, center_x, center_y;
static double scale_x, scale_y, scale;
static int center_hud;
static int margin_x, margin_y, box_w, box_h;
static double vignette_x, vignette_y, dim_growth;

static const char SJSON_MARKER[] = "// porthub-widescreen";
static const char LUA_MARKER[] = "-- porthub-widescreen";
static const char WS_DIR[] = ".porthub-widescreen";
static const char ORIG_DIR[] = "orig";

// ---------------------------------------------------------------- AST / SJSON

typedef enum { V_OBJ, V_ARR, V_STR, V_NUM, V_BOOL, V_NULL } VType;

typedef struct Value Value;
typedef struct Member {
    char *key, *raw_key;
    Value *val;
    struct Member *next;
} Member;

struct Value {
    VType type;
    union {
        struct { Member *head, *tail; } obj;
        struct { Value **items; size_t count, cap; } arr;
        struct { char *raw, *text; } str;
        struct { char *raw; double num; int is_int; long long ival; } num;
        int boolean;
    } u;
};

typedef struct {
    char *data;
    size_t len, cap;
    int oom;
} Buf;

static void buf_init(Buf *b) { memset(b, 0, sizeof *b); }
static void buf_free(Buf *b) { free(b->data); memset(b, 0, sizeof *b); }

static int buf_reserve(Buf *b, size_t extra)
{
    if (b->oom) return 0;
    if (extra > SIZE_MAX - b->len - 1) { b->oom = 1; return 0; }
    size_t need = b->len + extra + 1;
    if (need <= b->cap) return 1;
    size_t cap = b->cap ? b->cap : 256;
    while (cap < need) cap *= 2;
    char *p = realloc(b->data, cap);
    if (!p) { b->oom = 1; return 0; }
    b->data = p;
    b->cap = cap;
    return 1;
}

static void buf_put(Buf *b, const char *s, size_t n)
{
    if (!buf_reserve(b, n)) return;
    memcpy(b->data + b->len, s, n);
    b->len += n;
    b->data[b->len] = 0;
}

static void buf_puts(Buf *b, const char *s) { buf_put(b, s, strlen(s)); }

static void buf_printf(Buf *b, const char *fmt, ...)
{
    char tmp[512];
    va_list ap;
    va_start(ap, fmt);
    int n = vsnprintf(tmp, sizeof tmp, fmt, ap);
    va_end(ap);
    if (n < 0) { b->oom = 1; return; }
    if ((size_t)n < sizeof tmp) { buf_put(b, tmp, (size_t)n); return; }
    char *big = malloc((size_t)n + 1);
    if (!big) { b->oom = 1; return; }
    va_start(ap, fmt);
    vsnprintf(big, (size_t)n + 1, fmt, ap);
    va_end(ap);
    buf_put(b, big, (size_t)n);
    free(big);
}

static char *dup_range(const char *s, size_t n)
{
    char *p = malloc(n + 1);
    if (!p) return NULL;
    memcpy(p, s, n);
    p[n] = 0;
    return p;
}

static Value *val_new(VType type)
{
    Value *v = calloc(1, sizeof *v);
    if (v) v->type = type;
    return v;
}

static void val_free(Value *v)
{
    if (!v) return;
    if (v->type == V_OBJ) {
        Member *m = v->u.obj.head;
        while (m) {
            Member *next = m->next;
            free(m->key); free(m->raw_key); val_free(m->val); free(m);
            m = next;
        }
    } else if (v->type == V_ARR) {
        for (size_t i = 0; i < v->u.arr.count; ++i) val_free(v->u.arr.items[i]);
        free(v->u.arr.items);
    } else if (v->type == V_STR) {
        free(v->u.str.raw); free(v->u.str.text);
    } else if (v->type == V_NUM) {
        free(v->u.num.raw);
    }
    free(v);
}

static int obj_add_owned(Value *obj, char *key, char *raw_key, Value *val)
{
    if (!obj || obj->type != V_OBJ || !key || !raw_key || !val) return 0;
    Member *m = calloc(1, sizeof *m);
    if (!m) return 0;
    m->key = key; m->raw_key = raw_key; m->val = val;
    if (obj->u.obj.tail) obj->u.obj.tail->next = m;
    else obj->u.obj.head = m;
    obj->u.obj.tail = m;
    return 1;
}

static int obj_add(Value *obj, const char *key, Value *val)
{
    char *k = strdup(key);
    char *rk = strdup(key);
    if (!k || !rk || !obj_add_owned(obj, k, rk, val)) { free(k); free(rk); return 0; }
    return 1;
}

static Member *obj_find(Value *obj, const char *key)
{
    if (!obj || obj->type != V_OBJ) return NULL;
    for (Member *m = obj->u.obj.head; m; m = m->next)
        if (!strcmp(m->key, key)) return m;
    return NULL;
}

static Value *obj_get(Value *obj, const char *key)
{
    Member *m = obj_find(obj, key);
    return m ? m->val : NULL;
}

static int arr_push(Value *arr, Value *val)
{
    if (!arr || arr->type != V_ARR || !val) return 0;
    if (arr->u.arr.count == arr->u.arr.cap) {
        size_t cap = arr->u.arr.cap ? arr->u.arr.cap * 2 : 8;
        Value **p = realloc(arr->u.arr.items, cap * sizeof *p);
        if (!p) return 0;
        arr->u.arr.items = p;
        arr->u.arr.cap = cap;
    }
    arr->u.arr.items[arr->u.arr.count++] = val;
    return 1;
}

static Value *num_new_int(long long n)
{
    Value *v = val_new(V_NUM);
    if (!v) return NULL;
    v->u.num.is_int = 1;
    v->u.num.ival = n;
    v->u.num.num = (double)n;
    return v;
}

static Value *num_new_double(double d)
{
    Value *v = val_new(V_NUM);
    if (!v) return NULL;
    v->u.num.is_int = 0;
    v->u.num.num = d;
    return v;
}

static void num_clear_raw(Value *v) { free(v->u.num.raw); v->u.num.raw = NULL; }

static void num_assign_int(Value *v, long long n)
{
    num_clear_raw(v);
    v->u.num.is_int = 1;
    v->u.num.ival = n;
    v->u.num.num = (double)n;
}

static void num_assign_double(Value *v, double d)
{
    num_clear_raw(v);
    v->u.num.is_int = 0;
    v->u.num.num = d;
    v->u.num.ival = (long long)d;
}

static void num_add_int(Value *v, long long delta)
{
    if (v->u.num.is_int) {
        num_clear_raw(v);
        v->u.num.ival += delta;
        v->u.num.num = (double)v->u.num.ival;
    } else {
        num_assign_double(v, v->u.num.num + (double)delta);
    }
}

typedef struct {
    const char *s;
    size_t len, pos;
} Parser;

static void skip_ws(Parser *p)
{
    for (;;) {
        while (p->pos < p->len &&
               (p->s[p->pos] == ' ' || p->s[p->pos] == '\t' ||
                p->s[p->pos] == '\n' || p->s[p->pos] == '\r'))
            ++p->pos;
        if (p->pos + 1 < p->len && p->s[p->pos] == '/') {
            if (p->s[p->pos + 1] == '/') {
                p->pos += 2;
                while (p->pos < p->len && p->s[p->pos] != '\n') ++p->pos;
                continue;
            }
            if (p->s[p->pos + 1] == '*') {
                p->pos += 2;
                while (p->pos + 1 < p->len && !(p->s[p->pos] == '*' && p->s[p->pos + 1] == '/')) ++p->pos;
                if (p->pos + 1 < p->len) p->pos += 2;
                else p->pos = p->len;
                continue;
            }
        }
        break;
    }
}

static int parse_value(Parser *p, Value **out);

static int parse_quoted(Parser *p, char **raw_out, char **text_out)
{
    if (p->pos >= p->len || p->s[p->pos] != '"') return 0;
    size_t start = p->pos;
    if (p->pos + 2 < p->len && p->s[p->pos + 1] == '"' && p->s[p->pos + 2] == '"') {
        p->pos += 3;
        size_t body = p->pos, end = 0;
        int found = 0;
        while (p->pos < p->len) {
            if (p->pos + 2 < p->len && p->s[p->pos] == '"' && p->s[p->pos + 1] == '"' && p->s[p->pos + 2] == '"' &&
                !(p->pos + 3 < p->len && p->s[p->pos + 3] == '"')) {
                end = p->pos;
                p->pos += 3;
                found = 1;
                break;
            }
            ++p->pos;
        }
        if (!found) return 0;
        *raw_out = dup_range(p->s + start, p->pos - start);
        *text_out = dup_range(p->s + body, end - body);
    } else {
        p->pos += 1;
        size_t body = p->pos;
        while (p->pos < p->len && p->s[p->pos] != '"') ++p->pos;
        if (p->pos >= p->len) return 0;
        size_t end = p->pos++;
        *raw_out = dup_range(p->s + start, p->pos - start);
        *text_out = dup_range(p->s + body, end - body);
    }
    if (!*raw_out || !*text_out) { free(*raw_out); free(*text_out); *raw_out = *text_out = NULL; return 0; }
    return 1;
}

static int parse_key(Parser *p, char **raw_out, char **key_out)
{
    skip_ws(p);
    if (p->pos >= p->len) return 0;
    if (p->s[p->pos] == '"') return parse_quoted(p, raw_out, key_out);
    size_t start = p->pos;
    while (p->pos < p->len &&
           (isalnum((unsigned char)p->s[p->pos]) || p->s[p->pos] == '_'))
        ++p->pos;
    if (p->pos == start) return 0;
    *raw_out = dup_range(p->s + start, p->pos - start);
    *key_out = dup_range(p->s + start, p->pos - start);
    if (!*raw_out || !*key_out) { free(*raw_out); free(*key_out); *raw_out = *key_out = NULL; return 0; }
    return 1;
}

static int parse_object(Parser *p, Value **out)
{
    Value *obj = val_new(V_OBJ);
    if (!obj) return 0;
    ++p->pos; // {
    for (;;) {
        skip_ws(p);
        if (p->pos >= p->len) { val_free(obj); return 0; }
        if (p->s[p->pos] == '}') { ++p->pos; break; }
        char *raw = NULL, *key = NULL;
        if (!parse_key(p, &raw, &key)) { val_free(obj); return 0; }
        skip_ws(p);
        if (p->pos >= p->len || (p->s[p->pos] != '=' && p->s[p->pos] != ':')) {
            free(raw); free(key); val_free(obj); return 0;
        }
        ++p->pos;
        Value *val = NULL;
        if (!parse_value(p, &val) || !obj_add_owned(obj, key, raw, val)) {
            if (val) val_free(val); else { free(raw); free(key); }
            val_free(obj); return 0;
        }
        skip_ws(p);
        if (p->pos < p->len && p->s[p->pos] == ',') ++p->pos;
    }
    *out = obj;
    return 1;
}

static int parse_array(Parser *p, Value **out)
{
    Value *arr = val_new(V_ARR);
    if (!arr) return 0;
    ++p->pos; // [
    for (;;) {
        skip_ws(p);
        if (p->pos >= p->len) { val_free(arr); return 0; }
        if (p->s[p->pos] == ']') { ++p->pos; break; }
        Value *val = NULL;
        if (!parse_value(p, &val) || !arr_push(arr, val)) {
            if (val) val_free(val);
            val_free(arr); return 0;
        }
        skip_ws(p);
        if (p->pos < p->len && p->s[p->pos] == ',') ++p->pos;
    }
    *out = arr;
    return 1;
}

static int parse_value(Parser *p, Value **out)
{
    skip_ws(p);
    if (p->pos >= p->len) return 0;
    char c = p->s[p->pos];
    if (c == '{') return parse_object(p, out);
    if (c == '[') return parse_array(p, out);
    if (c == '"') {
        char *raw = NULL, *text = NULL;
        if (!parse_quoted(p, &raw, &text)) return 0;
        Value *v = val_new(V_STR);
        if (!v) { free(raw); free(text); return 0; }
        v->u.str.raw = raw; v->u.str.text = text;
        *out = v;
        return 1;
    }
    if (p->len - p->pos >= 4 && !strncmp(p->s + p->pos, "true", 4)) {
        p->pos += 4;
        Value *v = val_new(V_BOOL); if (!v) return 0;
        v->u.boolean = 1; *out = v; return 1;
    }
    if (p->len - p->pos >= 5 && !strncmp(p->s + p->pos, "false", 5)) {
        p->pos += 5;
        Value *v = val_new(V_BOOL); if (!v) return 0;
        v->u.boolean = 0; *out = v; return 1;
    }
    if (p->len - p->pos >= 4 && !strncmp(p->s + p->pos, "null", 4)) {
        p->pos += 4;
        Value *v = val_new(V_NULL); if (!v) return 0;
        *out = v; return 1;
    }
    size_t start = p->pos;
    while (p->pos < p->len) {
        unsigned char ch = (unsigned char)p->s[p->pos];
        if (isspace(ch) || ch == ',' || ch == ']' || ch == '}') break;
        ++p->pos;
    }
    if (p->pos == start) return 0;
    char *tok = dup_range(p->s + start, p->pos - start);
    if (!tok) return 0;
    int is_float = strpbrk(tok, ".eE") != NULL;
    char *end = NULL;
    errno = 0;
    if (is_float) {
        double d = strtod(tok, &end);
        if (!end || *end || end == tok || !isfinite(d)) { free(tok); return 0; }
        Value *v = val_new(V_NUM);
        if (!v) { free(tok); return 0; }
        v->u.num.raw = tok;
        v->u.num.num = d;
        v->u.num.is_int = 0;
        v->u.num.ival = (long long)d;
        *out = v;
        return 1;
    } else {
        long long n = strtoll(tok, &end, 10);
        if (!end || *end || end == tok) { free(tok); return 0; }
        Value *v = val_new(V_NUM);
        if (!v) { free(tok); return 0; }
        v->u.num.raw = tok;
        v->u.num.num = (double)n;
        v->u.num.is_int = 1;
        v->u.num.ival = n;
        *out = v;
        return 1;
    }
}

static Value *parse_sjson(const char *data, size_t len)
{
    Parser p = { data, len, 0 };
    skip_ws(&p);
    if (p.pos >= p.len || p.s[p.pos] != '{') return NULL;
    Value *root = NULL;
    if (!parse_value(&p, &root)) return NULL;
    skip_ws(&p);
    if (p.pos != p.len) { val_free(root); return NULL; }
    return root;
}

static void write_indent(Buf *b, int level)
{
    for (int i = 0; i < level; ++i) buf_put(b, "  ", 2);
}

static void write_number(Buf *b, const Value *v)
{
    if (v->u.num.raw) { buf_puts(b, v->u.num.raw); return; }
    if (v->u.num.is_int) {
        buf_printf(b, "%lld", v->u.num.ival);
        return;
    }
    double d = v->u.num.num;
    char tmp[64];
    if (!isfinite(d)) d = 0;
    if (d == 0) d = 0;
    snprintf(tmp, sizeof tmp, "%.9g", d);
    if (!strpbrk(tmp, ".eE")) strncat(tmp, ".0", sizeof tmp - strlen(tmp) - 1);
    buf_puts(b, tmp);
}

static void write_value(Buf *b, const Value *v, int level)
{
    if (!v) { buf_puts(b, "null"); return; }
    switch (v->type) {
    case V_OBJ: {
        if (!v->u.obj.head) { buf_puts(b, "{}"); return; }
        buf_puts(b, "{\n");
        for (const Member *m = v->u.obj.head; m; m = m->next) {
            write_indent(b, level + 1);
            buf_puts(b, m->raw_key);
            buf_puts(b, " = ");
            write_value(b, m->val, level + 1);
            buf_put(b, "\n", 1);
        }
        write_indent(b, level);
        buf_puts(b, "}");
        break;
    }
    case V_ARR: {
        if (!v->u.arr.count) { buf_puts(b, "[]"); return; }
        buf_puts(b, "[\n");
        for (size_t i = 0; i < v->u.arr.count; ++i) {
            write_indent(b, level + 1);
            write_value(b, v->u.arr.items[i], level + 1);
            buf_put(b, "\n", 1);
        }
        write_indent(b, level);
        buf_puts(b, "]");
        break;
    }
    case V_STR: buf_puts(b, v->u.str.raw); break;
    case V_NUM: write_number(b, v); break;
    case V_BOOL: buf_puts(b, v->u.boolean ? "true" : "false"); break;
    case V_NULL: buf_puts(b, "null"); break;
    }
}

// ---------------------------------------------------------------- rules

static int add_offset(Value *obj, const char *field, long long delta)
{
    Value *f = obj_get(obj, field);
    if (!f) {
        f = num_new_int(0);
        if (!f || !obj_add(obj, field, f)) { if (f) val_free(f); return 0; }
    }
    if (f->type != V_NUM) return 0;
    num_add_int(f, delta);
    return 1;
}

static int apply_gui_game_rule(Value *root, const WsGuiRule *r)
{
    Value *screen = obj_get(root, r->screen);
    Value *child = obj_get(screen, r->child);
    Value *field = obj_get(child, r->field);
    if (!screen || screen->type != V_OBJ || !child || child->type != V_OBJ ||
        !field || field->type != V_NUM) return 0;
    long long center_dx = center_x - 960, center_dy = center_y - 540;
    long long right_dx = virt_w - 1920, bottom_dy = virt_h - 1080;
    switch (r->op) {
    case OP_X_CENTER: num_add_int(field, center_dx); break;
    case OP_Y_CENTER: num_add_int(field, center_dy); break;
    case OP_X_LEFT:
        if (center_hud) num_add_int(field, center_dx);
        break;
    case OP_Y_TOP:
        if (center_hud) num_add_int(field, center_dy);
        break;
    case OP_X_RIGHT:
        num_add_int(field, center_hud ? center_dx : right_dx);
        break;
    case OP_Y_BOTTOM:
        num_add_int(field, center_hud ? center_dy : bottom_dy);
        break;
    case OP_WIDTH_RIGHT: num_add_int(field, right_dx); break;
    case OP_HEIGHT_BOTTOM: num_add_int(field, bottom_dy); break;
    default: return 0;
    }
    return 1;
}

static int apply_anim_game_rule(Value *root, const WsAnimRule *r)
{
    Value *arr = obj_get(root, "Animations");
    if (!arr || arr->type != V_ARR) return 0;
    double factor = r->op == OP_SCALE_X ? scale_x : r->op == OP_SCALE_Y ? scale_y : scale;
    for (size_t i = 0; i < arr->u.arr.count; ++i) {
        Value *item = arr->u.arr.items[i];
        if (!item || item->type != V_OBJ) continue;
        Value *name = obj_get(item, "Name");
        if (!name || name->type != V_STR || strcmp(name->u.str.text, r->name)) continue;
        Value *f = obj_get(item, r->field);
        if (!f) {
            f = num_new_double(1.0 * factor);
            if (!f || !obj_add(item, r->field, f)) { if (f) val_free(f); return 0; }
            continue;
        }
        if (f->type != V_NUM) return 0;
        num_assign_double(f, f->u.num.num * factor);
    }
    return 1;
}

static int apply_obs_game_rule(Value *root, const WsObsRule *r)
{
    Value *arr = obj_get(root, "Obstacles");
    if (!arr || arr->type != V_ARR) return 0;
    for (size_t i = 0; i < arr->u.arr.count; ++i) {
        Value *item = arr->u.arr.items[i];
        if (!item || item->type != V_OBJ) continue;
        Value *name = obj_get(item, "Name");
        if (!name || name->type != V_STR || strcmp(name->u.str.text, r->name)) continue;
        Value *thing = obj_get(item, "Thing");
        if (!thing) {
            thing = val_new(V_OBJ);
            if (!thing || !obj_add(item, "Thing", thing)) { if (thing) val_free(thing); return 0; }
        }
        if (thing->type != V_OBJ) return 0;
        if (r->op == OP_CENTER_TRAY) {
            long long dx = (long long)(center_x - 960) * 2;
            long long dy = (long long)(virt_h - 1080) * (center_hud ? 1 : 2);
            if (!add_offset(thing, "OffsetX", dx) || !add_offset(thing, "OffsetY", dy)) return 0;
        } else if (r->op == OP_TOP_BOTTOM_TRAYS) {
            long long dy = (long long)(center_y - 540) * 2;
            if (!add_offset(thing, "OffsetY", dy)) return 0;
        } else return 0;
    }
    return 1;
}

static int patch_sjson_for_file(const char *rel, const char *src, size_t len,
                                char **out, size_t *out_len)
{
    Value *root = parse_sjson(src, len);
    if (!root) {
        fprintf(stderr, "[hades] widescreen: cannot parse %s\n", rel);
        return 0;
    }
    if (!strncmp(rel, "GUI/", 4)) {
        for (size_t i = 0; i < sizeof ws_gui_rules / sizeof ws_gui_rules[0]; ++i) {
            const WsGuiRule *r = &ws_gui_rules[i];
            if (strcmp(r->file, rel)) continue;
            if (!apply_gui_game_rule(root, r)) {
                fprintf(stderr, "[hades] widescreen: %s missing %s.%s.%s\n",
                        rel, r->screen, r->child, r->field);
                val_free(root);
                return 0;
            }
        }
    } else if (!strncmp(rel, "Animations/", 11)) {
        for (size_t i = 0; i < sizeof ws_anim_rules / sizeof ws_anim_rules[0]; ++i) {
            const WsAnimRule *r = &ws_anim_rules[i];
            if (strcmp(r->file, rel)) continue;
            if (!apply_anim_game_rule(root, r)) { val_free(root); return 0; }
        }
    } else if (!strncmp(rel, "Obstacles/", 10)) {
        for (size_t i = 0; i < sizeof ws_obs_rules / sizeof ws_obs_rules[0]; ++i) {
            const WsObsRule *r = &ws_obs_rules[i];
            if (strcmp(r->file, rel)) continue;
            if (!apply_obs_game_rule(root, r)) { val_free(root); return 0; }
        }
    }
    Buf b;
    buf_init(&b);
    buf_printf(&b, "%s %dx%d\n", SJSON_MARKER, virt_w, virt_h);
    write_value(&b, root, 0);
    buf_put(&b, "\n", 1);
    val_free(root);
    if (b.oom) { buf_free(&b); return 0; }
    *out = b.data;
    *out_len = b.len;
    return 1;
}

// ---------------------------------------------------------------- UIData.lua

static void append_hud_snippet(Buf *b)
{
    buf_printf(b, "\n%s %dx%d\n", LUA_MARKER, virt_w, virt_h);
    buf_puts(b, "do\n");
    buf_printf(b, "  local marginX, marginY = %d, %d\n", margin_x, margin_y);
    buf_printf(b, "  local vignetteScaleX, vignetteScaleY, dimGrowth = %.9g, %.9g, %.9g\n",
               vignette_x, vignette_y, dim_growth);
    buf_puts(b, "  local zoom = 1.0\n");
    buf_puts(b, "  local screenIds, dimIds = {}, {}\n");
    buf_puts(b, "  local function zoomed(cameraCall)\n");
    buf_puts(b, "    return function(args)\n");
    buf_puts(b, "      if args ~= nil and args.Fraction ~= nil then args.Fraction = args.Fraction * zoom end\n");
    buf_puts(b, "      return cameraCall(args)\n");
    buf_puts(b, "    end\n");
    buf_puts(b, "  end\n");
    buf_puts(b, "  AdjustZoom = zoomed(AdjustZoom)\n");
    buf_puts(b, "  FocusCamera = zoomed(FocusCamera)\n");
    buf_puts(b, "  if SaveIgnores ~= nil then\n");
    buf_puts(b, "    SaveIgnores.ScreenWidth, SaveIgnores.ScreenHeight = true, true\n");
    buf_puts(b, "    SaveIgnores.ScreenCenterX, SaveIgnores.ScreenCenterY = true, true\n");
    buf_puts(b, "  end\n");
    buf_puts(b, "  local function shift(args)\n");
    buf_puts(b, "    args.OffsetX = (args.OffsetX or 0) + marginX\n");
    buf_puts(b, "    args.OffsetY = (args.OffsetY or 0) + marginY\n");
    buf_puts(b, "  end\n");
    buf_puts(b, "  local function isScreenTarget(args)\n");
    buf_puts(b, "    return args ~= nil and args.DestinationId == nil and args.Id ~= nil and screenIds[args.Id]\n");
    buf_puts(b, "  end\n");
    buf_puts(b, "  local spawnObstacle = SpawnObstacle\n");
    buf_puts(b, "  SpawnObstacle = function(args)\n");
    buf_puts(b, "    if args == nil or args.DestinationId ~= nil or args.LocationX ~= nil or args.LocationY ~= nil\n");
    buf_puts(b, "       or (args.OffsetX == nil and args.OffsetY == nil) then\n");
    buf_puts(b, "      return spawnObstacle(args)\n");
    buf_puts(b, "    end\n");
    buf_puts(b, "    shift(args)\n");
    buf_puts(b, "    local id = spawnObstacle(args)\n");
    buf_puts(b, "    if id ~= nil then\n");
    buf_puts(b, "      screenIds[id] = true\n");
    buf_puts(b, "      dimIds[id] = args.Name == \"rectangle01\" or nil\n");
    buf_puts(b, "    end\n");
    buf_puts(b, "    return id\n");
    buf_puts(b, "  end\n");
    buf_puts(b, "  local teleport = Teleport\n");
    buf_puts(b, "  Teleport = function(args)\n");
    buf_puts(b, "    if isScreenTarget(args) then shift(args) end\n");
    buf_puts(b, "    return teleport(args)\n");
    buf_puts(b, "  end\n");
    buf_puts(b, "  local move = Move\n");
    buf_puts(b, "  Move = function(args)\n");
    buf_puts(b, "    if isScreenTarget(args) and args.OffsetX ~= nil and args.OffsetY ~= nil then shift(args) end\n");
    buf_puts(b, "    return move(args)\n");
    buf_puts(b, "  end\n");
    buf_puts(b, "  local createAnimation = CreateAnimation\n");
    buf_puts(b, "  CreateAnimation = function(args)\n");
    buf_puts(b, "    if args ~= nil and args.UseScreenLocation then shift(args) end\n");
    buf_puts(b, "    return createAnimation(args)\n");
    buf_puts(b, "  end\n");
    buf_puts(b, "  local setAnimation = SetAnimation\n");
    buf_puts(b, "  SetAnimation = function(args)\n");
    buf_puts(b, "    local result = setAnimation(args)\n");
    buf_puts(b, "    if args ~= nil and args.Name == \"VignetteOverlay\" and args.DestinationId ~= nil then\n");
    buf_puts(b, "      SetScaleX({ Id = args.DestinationId, Fraction = vignetteScaleX })\n");
    buf_puts(b, "      SetScaleY({ Id = args.DestinationId, Fraction = vignetteScaleY })\n");
    buf_puts(b, "    end\n");
    buf_puts(b, "    return result\n");
    buf_puts(b, "  end\n");
    buf_puts(b, "  local setScale = SetScale\n");
    buf_puts(b, "  SetScale = function(args)\n");
    buf_puts(b, "    if args ~= nil and args.Id ~= nil and dimIds[args.Id] and (args.Fraction or 0) >= 10 then\n");
    buf_puts(b, "      args.Fraction = args.Fraction * dimGrowth\n");
    buf_puts(b, "    end\n");
    buf_puts(b, "    return setScale(args)\n");
    buf_puts(b, "  end\n");
    buf_puts(b, "end\n");
}

static int patch_uidata_lua(const char *src, size_t len, char **out, size_t *out_len)
{
    static const char *const names[4] = { "ScreenWidth", "ScreenHeight", "ScreenCenterX", "ScreenCenterY" };
    char values[4][32];
    snprintf(values[0], sizeof values[0], "%d", virt_w);
    snprintf(values[1], sizeof values[1], "%d", virt_h);
    snprintf(values[2], sizeof values[2], "%d", center_x);
    snprintf(values[3], sizeof values[3], "%d", center_y);
    int found[4] = {0, 0, 0, 0};
    Buf b;
    buf_init(&b);
    size_t pos = 0;
    while (pos < len) {
        size_t start = pos;
        while (pos < len && src[pos] != '\n') ++pos;
        size_t end = pos;
        int had_nl = 0;
        if (pos < len && src[pos] == '\n') { had_nl = 1; ++pos; }
        size_t content_end = end;
        int cr = 0;
        if (content_end > start && src[content_end - 1] == '\r') { cr = 1; --content_end; }
        int replaced = 0;
        for (int i = 0; i < 4; ++i) {
            size_t nlen = strlen(names[i]);
            if (content_end - start < nlen || memcmp(src + start, names[i], nlen)) continue;
            size_t j = start + nlen;
            while (j < content_end && (src[j] == ' ' || src[j] == '\t')) ++j;
            if (j >= content_end || src[j] != '=') continue;
            buf_printf(&b, "%s = %s", names[i], values[i]);
            if (cr) buf_put(&b, "\r", 1);
            if (had_nl) buf_put(&b, "\n", 1);
            found[i] = 1;
            replaced = 1;
            break;
        }
        if (!replaced) {
            buf_put(&b, src + start, end - start);
            if (had_nl) buf_put(&b, "\n", 1);
        }
    }
    for (int i = 0; i < 4; ++i) {
        if (!found[i]) {
            fprintf(stderr, "[hades] widescreen: UIData.lua missing %s\n", names[i]);
            buf_free(&b);
            return 0;
        }
    }
    if (b.len && b.data[b.len - 1] != '\n') buf_put(&b, "\n", 1);
    append_hud_snippet(&b);
    if (b.oom) { buf_free(&b); return 0; }
    *out = b.data;
    *out_len = b.len;
    return 1;
}

// ---------------------------------------------------------------- files

typedef struct Pending {
    char *path;
    char *data;
    size_t len;
    struct Pending *next;
} Pending;

static Pending *pending_head, *pending_tail;

static int pending_add(const char *path, char *data, size_t len)
{
    Pending *p = calloc(1, sizeof *p);
    if (!p) { free(data); return 0; }
    p->path = strdup(path);
    if (!p->path) { free(p); free(data); return 0; }
    p->data = data; p->len = len;
    if (pending_tail) pending_tail->next = p;
    else pending_head = p;
    pending_tail = p;
    return 1;
}

static void pending_free(void)
{
    Pending *p = pending_head;
    while (p) {
        Pending *next = p->next;
        free(p->path); free(p->data); free(p);
        p = next;
    }
    pending_head = pending_tail = NULL;
}

static int read_file(const char *path, char **data, size_t *len)
{
    FILE *f = fopen(path, "rb");
    if (!f) return 0;
    if (fseek(f, 0, SEEK_END)) { fclose(f); return 0; }
    long size = ftell(f);
    if (size < 0 || size > (512L << 20)) { fclose(f); return 0; }
    rewind(f);
    char *buf = malloc((size_t)size + 1);
    if (!buf) { fclose(f); return 0; }
    if (size && fread(buf, 1, (size_t)size, f) != (size_t)size) { free(buf); fclose(f); return 0; }
    fclose(f);
    buf[size] = 0;
    *data = buf;
    if (len) *len = (size_t)size;
    return 1;
}

static int write_file_atomic(const char *path, const char *data, size_t len)
{
    char temp[PATH_MAX];
    if (snprintf(temp, sizeof temp, "%s.porthub-tmp", path) >= (int)sizeof temp) return 0;
    FILE *f = fopen(temp, "wb");
    if (!f) return 0;
    int ok = !len || fwrite(data, 1, len, f) == len;
    if (fclose(f)) ok = 0;
    if (!ok) { unlink(temp); return 0; }
    if (rename(temp, path)) { unlink(temp); return 0; }
    return 1;
}

static int file_equals(const char *path, const char *data, size_t len)
{
    char *cur = NULL;
    size_t cur_len = 0;
    if (!read_file(path, &cur, &cur_len)) return 0;
    int same = cur_len == len && (!len || !memcmp(cur, data, len));
    free(cur);
    return same;
}

static int mkdir_p(const char *path)
{
    char tmp[PATH_MAX];
    if (snprintf(tmp, sizeof tmp, "%s", path) >= (int)sizeof tmp) return 0;
    size_t n = strlen(tmp);
    while (n > 1 && tmp[n - 1] == '/') tmp[--n] = 0;
    for (char *p = tmp + 1; *p; ++p) {
        if (*p != '/') continue;
        *p = 0;
        if (mkdir(tmp, 0755) && errno != EEXIST) return 0;
        *p = '/';
    }
    if (mkdir(tmp, 0755) && errno != EEXIST) return 0;
    return 1;
}

static int mkdir_parent(const char *path)
{
    char tmp[PATH_MAX];
    if (snprintf(tmp, sizeof tmp, "%s", path) >= (int)sizeof tmp) return 0;
    char *slash = strrchr(tmp, '/');
    if (!slash) return 1;
    if (slash == tmp) { slash[1] = 0; return 1; }
    *slash = 0;
    return mkdir_p(tmp);
}

static int contains_bytes(const char *data, size_t len, const char *needle)
{
    size_t n = strlen(needle);
    if (!n || len < n) return 0;
    for (size_t i = 0; i + n <= len; ++i) {
        if (data[i] == needle[0] && !memcmp(data + i, needle, n)) return 1;
    }
    return 0;
}

static int build_orig_path(const char *root, const char *rel, char *out, size_t cap)
{
    int n = snprintf(out, cap, "%s/%s/%s/%s", root, WS_DIR, ORIG_DIR, rel);
    return n > 0 && (size_t)n < cap;
}

// Reads the pristine source for rel, refreshing its backup when the game file
// was reinstalled/updated (i.e. is no longer our marker output).
static int load_base_source(const char *root, const char *rel, const char *marker,
                            char **base, size_t *base_len)
{
    char path[PATH_MAX], orig[PATH_MAX];
    if (snprintf(path, sizeof path, "%s/%s", root, rel) >= (int)sizeof path ||
        !build_orig_path(root, rel, orig, sizeof orig)) return 0;
    char *cur = NULL, *bak = NULL;
    size_t cur_len = 0, bak_len = 0;
    int has_cur = read_file(path, &cur, &cur_len);
    int has_bak = read_file(orig, &bak, &bak_len);
    if (!has_bak) {
        if (!has_cur) { free(cur); free(bak); return 0; }
        if (!mkdir_parent(orig) || !write_file_atomic(orig, cur, cur_len)) {
            free(cur); free(bak); return 0;
        }
        *base = cur; *base_len = cur_len;
        return 1;
    }
    if (has_cur && !contains_bytes(cur, cur_len, marker)) {
        // Game file was replaced with a fresh original (or a new version).
        if (!write_file_atomic(orig, cur, cur_len)) { free(cur); free(bak); return 0; }
        free(bak);
        *base = cur; *base_len = cur_len;
        return 1;
    }
    free(cur);
    *base = bak; *base_len = bak_len;
    return 1;
}

static void compute_hud_box(void)
{
    double screen_aspect = (double)virt_w / virt_h;
    const double standard = 16.0 / 9.0, full_up_to = 12.0 / 5.0, single_up_to = 4.0, wide = 64.0 / 27.0;
    double aspect = screen_aspect < standard ? standard :
                    screen_aspect <= full_up_to ? screen_aspect :
                    screen_aspect <= single_up_to ? wide : standard;
    box_w = aspect < screen_aspect ? (int)lround(virt_h * aspect) : virt_w;
    box_h = aspect > screen_aspect ? (int)lround(virt_w / aspect) : virt_h;
    margin_x = (virt_w - box_w) / 2;
    margin_y = (virt_h - box_h) / 2;
    vignette_x = (double)virt_w / 1920.0;
    vignette_y = (double)virt_h / 1080.0;
    dim_growth = fmax(1.0, fmax(virt_w / 4800.0, virt_h / 2700.0));
}

static int set_profile_int(Value *root, const char *key, long long value)
{
    Value *f = obj_get(root, key);
    if (!f) {
        f = num_new_int(value);
        if (!f || !obj_add(root, key, f)) { if (f) val_free(f); return 0; }
        return 1;
    }
    if (f->type != V_NUM) return 0;
    num_assign_int(f, value);
    return 1;
}

static void patch_profiles(const char *root)
{
    char dir[PATH_MAX];
    if (snprintf(dir, sizeof dir, "%s/Users/Player/AppData/LocalLow/Saved Games/Hades", root) >= (int)sizeof dir)
        return;
    DIR *d = opendir(dir);
    if (!d) return;
    struct dirent *e;
    while ((e = readdir(d))) {
        const char *name = e->d_name;
        size_t n = strlen(name);
        if (strncmp(name, "Profile", 7) || n < 12 || strcmp(name + n - 5, ".sjson")) continue;
        char path[PATH_MAX];
        if (snprintf(path, sizeof path, "%s/%s", dir, name) >= (int)sizeof path) continue;
        char *src = NULL;
        size_t len = 0;
        if (!read_file(path, &src, &len)) continue;
        Value *rootv = parse_sjson(src, len);
        if (!rootv || rootv->type != V_OBJ) {
            fprintf(stderr, "[hades] widescreen: cannot parse %s\n", path);
            free(src); val_free(rootv);
            continue;
        }
        int ok = set_profile_int(rootv, "X", screen_w) &&
                 set_profile_int(rootv, "Y", screen_h) &&
                 set_profile_int(rootv, "WindowWidth", screen_w) &&
                 set_profile_int(rootv, "WindowHeight", screen_h);
        if (ok) {
            Value *wx = obj_get(rootv, "WindowX");
            Value *wy = obj_get(rootv, "WindowY");
            if (!wx) ok = set_profile_int(rootv, "WindowX", 100);
            else if (wx->type == V_NUM && wx->u.num.num >= 32767) num_assign_int(wx, 100);
            if (ok) {
                if (!wy) ok = set_profile_int(rootv, "WindowY", 100);
                else if (wy->type == V_NUM && wy->u.num.num >= 32767) num_assign_int(wy, 100);
            }
        }
        if (ok) {
            Buf b;
            buf_init(&b);
            write_value(&b, rootv, 0);
            buf_put(&b, "\n", 1);
            if (!b.oom && (b.len != len || memcmp(b.data, src, len)))
                pending_add(path, b.data, b.len);
            else
                buf_free(&b);
        }
        free(src);
        val_free(rootv);
    }
    closedir(d);
}

static int write_pending(void)
{
    for (Pending *p = pending_head; p; p = p->next) {
        if (file_equals(p->path, p->data, p->len)) continue;
        if (!write_file_atomic(p->path, p->data, p->len)) {
            fprintf(stderr, "[hades] widescreen: cannot write %s: %s\n", p->path, strerror(errno));
            return 0;
        }
    }
    return 1;
}

static int patch_files(const char *root)
{
    pending_free();
    for (size_t i = 0; i < sizeof ws_files / sizeof ws_files[0]; ++i) {
        const char *rel_file = ws_files[i];
        char rel[PATH_MAX], path[PATH_MAX], orig[PATH_MAX];
        if (snprintf(rel, sizeof rel, "Content/Game/%s", rel_file) >= (int)sizeof rel ||
            snprintf(path, sizeof path, "%s/%s", root, rel) >= (int)sizeof path ||
            !build_orig_path(root, rel, orig, sizeof orig)) goto fail;
        char *base = NULL;
        size_t base_len = 0;
        if (!load_base_source(root, rel, SJSON_MARKER, &base, &base_len)) {
            fprintf(stderr, "[hades] widescreen: missing %s\n", path);
            goto fail;
        }
        char *source = base;
        size_t source_len = base_len;
        char *fps = NULL;
        if (!strcmp(rel_file, "GUI/ResolutionScreen.sjson")) {
            fps = fps_patch_resolution_sjson(base, base_len, &source_len);
            if (!fps) { free(base); goto fail; }
            if (fps != base) source = fps;
        }
        char *out = NULL;
        size_t out_len = 0;
        int ok = patch_sjson_for_file(rel_file, source, source_len, &out, &out_len);
        if (fps && fps != base) free(fps);
        free(base);
        if (!ok) goto fail;
        if (!pending_add(path, out, out_len)) goto fail;
    }
    {
        static const char uid_rel[] = "Content/Scripts/UIData.lua";
        char path[PATH_MAX];
        if (snprintf(path, sizeof path, "%s/%s", root, uid_rel) >= (int)sizeof path) goto fail;
        char *base = NULL;
        size_t base_len = 0;
        if (!load_base_source(root, uid_rel, LUA_MARKER, &base, &base_len)) {
            fprintf(stderr, "[hades] widescreen: missing %s\n", path);
            goto fail;
        }
        char *out = NULL;
        size_t out_len = 0;
        int ok = patch_uidata_lua(base, base_len, &out, &out_len);
        free(base);
        if (!ok) goto fail;
        if (!pending_add(path, out, out_len)) goto fail;
    }
    patch_profiles(root); // best effort; a bad save file never aborts the patch
    if (!write_pending()) goto fail;
    pending_free();
    return 1;
fail:
    pending_free();
    return 0;
}

// ---------------------------------------------------------------- engine patch

static uint32_t rd32(const uint8_t *p)
{
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}
static void wr32(uint8_t *p, uint32_t v)
{
    p[0] = (uint8_t)v; p[1] = (uint8_t)(v >> 8); p[2] = (uint8_t)(v >> 16); p[3] = (uint8_t)(v >> 24);
}
static void wrfloat(uint8_t *p, double d)
{
    float f = (float)d;
    uint32_t v;
    memcpy(&v, &f, sizeof v);
    wr32(p, v);
}
static int wild_ok(const uint8_t *p, size_t n)
{
    for (size_t i = 0; i < n; ++i) if (p[i] == '\n') return 0; // Python re '.' doesn't match \n
    return 1;
}

static size_t patch_viewport(uint8_t *buf, size_t size, int write)
{
    size_t count = 0;
    for (size_t i = 0; i + 20 <= size; ) {
        if (buf[i] == 0xc7 && wild_ok(buf + i + 1, 5) && rd32(buf + i + 6) == 1920 &&
            buf[i + 10] == 0xc7 && wild_ok(buf + i + 11, 5) && rd32(buf + i + 16) == 1080) {
            if (write) { wr32(buf + i + 6, (uint32_t)virt_w); wr32(buf + i + 16, (uint32_t)virt_h); }
            ++count;
            i += 20;
        } else ++i;
    }
    return count;
}

static size_t patch_fullscreen_vector(uint8_t *buf, size_t size, int write)
{
    uint8_t pat[8];
    wrfloat(pat, 1920.0); wrfloat(pat + 4, 1080.0);
    size_t count = 0;
    for (size_t i = 0; i + 8 <= size; ) {
        if (memcmp(buf + i, pat, 8)) { ++i; continue; }
        if (write) { wrfloat(buf + i, (double)virt_w); wrfloat(buf + i + 4, (double)virt_h); }
        ++count;
        i += 8;
    }
    return count;
}

static size_t patch_width_height_floats(uint8_t *buf, size_t size, int write)
{
    uint8_t pat[16];
    wrfloat(pat, 1080.0); wrfloat(pat + 4, 1440.0); wrfloat(pat + 8, 1632.0); wrfloat(pat + 12, 1920.0);
    size_t count = 0;
    for (size_t i = 0; i + 16 <= size; ) {
        if (memcmp(buf + i, pat, 16)) { ++i; continue; }
        if (write) { wrfloat(buf + i, (double)virt_h); wrfloat(buf + i + 12, (double)virt_w); }
        ++count;
        i += 16;
    }
    return count;
}

static size_t patch_screencenter_vector(uint8_t *buf, size_t size, int write)
{
    uint8_t pat[8];
    wrfloat(pat, 960.0); wrfloat(pat + 4, 540.0);
    size_t count = 0;
    for (size_t i = 0; i + 8 <= size; ) {
        if (memcmp(buf + i, pat, 8)) { ++i; continue; }
        if (write) { wrfloat(buf + i, (double)center_x); wrfloat(buf + i + 4, (double)center_y); }
        ++count;
        i += 8;
    }
    return count;
}

int widescreen_patch_engine(uint8_t *base, size_t size)
{
    if (!active || !base || !size) return 0;
    size_t vp = patch_viewport(base, size, 0);
    size_t fs = patch_fullscreen_vector(base, size, 0);
    size_t wh = patch_width_height_floats(base, size, 0);
    size_t sc = patch_screencenter_vector(base, size, 0);
    if (!vp || !fs || !wh || !sc) {
        fprintf(stderr, "[hades] widescreen: engine patterns not found (viewport=%zu fullscreen=%zu width=%zu center=%zu)\n",
                vp, fs, wh, sc);
        return 0;
    }
    size_t mlen = (size + 4095) & ~(size_t)4095;
    if (mprotect(base, mlen, PROT_READ | PROT_WRITE | PROT_EXEC)) {
        fprintf(stderr, "[hades] widescreen: mprotect engine failed: %s\n", strerror(errno));
        return 0;
    }
    patch_viewport(base, size, 1);
    patch_fullscreen_vector(base, size, 1);
    patch_width_height_floats(base, size, 1);
    patch_screencenter_vector(base, size, 1);
    __builtin___clear_cache((char *)base, (char *)base + size);
    fprintf(stderr, "[hades] widescreen: engine patched (viewport=%zu fullscreen=%zu width=%zu center=%zu)\n",
            vp, fs, wh, sc);
    return 1;
}

// ---------------------------------------------------------------- public API

static int copy_file(const char *src, const char *dst)
{
    char *data = NULL;
    size_t len = 0;
    if (!read_file(src, &data, &len)) return 0;
    if (!mkdir_parent(dst)) { free(data); return 0; }
    int ok = write_file_atomic(dst, data, len);
    free(data);
    return ok;
}

void widescreen_restore_files(const char *root)
{
    static const char uid_rel[] = "Content/Scripts/UIData.lua";
    for (size_t i = 0; i <= sizeof ws_files / sizeof ws_files[0]; ++i) {
        char rel[PATH_MAX], src[PATH_MAX], dst[PATH_MAX];
        if (i == sizeof ws_files / sizeof ws_files[0]) {
            snprintf(rel, sizeof rel, "%s", uid_rel);
        } else {
            snprintf(rel, sizeof rel, "Content/Game/%s", ws_files[i]);
        }
        if (!build_orig_path(root, rel, src, sizeof src)) continue;
        if (snprintf(dst, sizeof dst, "%s/%s", root, rel) >= (int)sizeof dst) continue;
        if (access(src, R_OK) == 0) copy_file(src, dst);
    }
}

int widescreen_prepare(const char *root, int width, int height)
{
    active = 0;
    if (!root || width <= 0 || height <= 0) return 0;
    if (width < height) { int t = width; width = height; height = t; }
    double aspect = (double)width / height;
    double standard = 16.0 / 9.0;
    if (fabs(aspect - standard) < 0.005) {
        fprintf(stderr, "[hades] widescreen: %dx%d is 16:9, native scaling\n", width, height);
        return 0;
    }
    screen_w = width; screen_h = height;
    if (aspect > standard) {
        virt_w = (int)llround(1080.0 * width / height);
        virt_h = 1080;
    } else {
        virt_w = 1920;
        virt_h = (int)llround(1920.0 * height / width);
    }
    if (virt_w < 1920) virt_w = 1920;
    if (virt_h < 1080) virt_h = 1080;
    center_x = virt_w / 2;
    center_y = virt_h / 2;
    scale_x = (double)virt_w / 1920.0;
    scale_y = (double)virt_h / 1080.0;
    scale = fmax(scale_x, scale_y);
    center_hud = aspect >= 48.0 / 9.0;
    compute_hud_box();
    fprintf(stderr, "[hades] widescreen: %dx%d -> virtual %dx%d (HUD %dx%d margins %d,%d, %s)\n",
            screen_w, screen_h, virt_w, virt_h, box_w, box_h, margin_x, margin_y,
            center_hud ? "center" : "expand");
    if (!patch_files(root)) {
        fprintf(stderr, "[hades] widescreen: file patch failed; keeping 16:9\n");
        widescreen_restore_files(root);
        return 0;
    }
    active = 1;
    return 1;
}

int widescreen_active(void) { return active; }

void widescreen_describe(int *w, int *h, int *vw, int *vh)
{
    if (w) *w = screen_w;
    if (h) *h = screen_h;
    if (vw) *vw = virt_w;
    if (vh) *vh = virt_h;
}
