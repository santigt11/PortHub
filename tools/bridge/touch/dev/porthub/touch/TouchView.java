package dev.porthub.touch;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import java.util.Arrays;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/** Draws a layout. It plays with it, or after [edit] lets the player move the controls around. */
@SuppressLint("ViewConstructor")
public class TouchView extends View {
    public interface Listener {
        /** The controls' state, each time it changes. */
        void pad(int buttons, float[] axes);
        /** The PortHub button was tapped. */
        default void menu() { }
        /** A finger that isn't on a control belongs to the game. */
        default void game(float x, float y, boolean down) { }
        /** In the editor, something was selected or moved. */
        default void edited() { }
    }

    private static final int FILL = 0xFF6A5577, EDGE = 0xFFC9B2F5, SELECTED = 0xFFFFFFFF, MENU = 0xFF7C4DC4;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private final RectF dirty = new RectF();
    /** What was last drawn, to redraw only on a visible change. */
    private int[] look;
    private final TouchEngine engine;
    private final Listener listener;
    private TouchEdit edit;
    private boolean onlyMenu;
    private int insetLeft, insetTop, insetRight, insetBottom;
    /** The finger whose touches go to the game, and the one that drags a control, or -1. */
    private int gameFinger = -1, dragFinger = -1;
    private float gameX, gameY, dragX, dragY;
    private boolean moved;

    public TouchView(Context c, TouchProfile p, Listener l) { super(c); engine = new TouchEngine(p); listener = l; }

    /** Null goes back to playing. */
    public void edit(TouchEdit e) { release(); edit = e; if (e != null) engine.use(e.profile()); invalidate(); }
    public void use(TouchProfile p) { release(); engine.use(p); invalidate(); }
    /** Leaves only the PortHub button, for a player who turned the controls off. */
    public void onlyMenu(boolean only) { release(); onlyMenu = only; invalidate(); }
    /** The edges that cutouts cover. */
    public void insets(int l, int t, int r, int b) { insetLeft = l; insetTop = t; insetRight = r; insetBottom = b; place(); }

    private void place() { release(); engine.area(insetLeft, insetTop, getWidth() - insetLeft - insetRight, getHeight() - insetTop - insetBottom); invalidate(); }
    @Override protected void onSizeChanged(int w, int h, int ow, int oh) { place(); }

    /** Lets go of everything, so nothing stays pressed when the controls go away. */
    public void release() {
        engine.releaseAll();
        if (gameFinger >= 0) listener.game(gameX, gameY, false);
        gameFinger = dragFinger = -1;
        listener.pad(0, new float[6]);
        invalidate();
    }
    @Override protected void onWindowVisibilityChanged(int v) { super.onWindowVisibilityChanged(v); if (v != VISIBLE) release(); }
    @Override protected void onDetachedFromWindow() { release(); super.onDetachedFromWindow(); }

    private void game(MotionEvent e, int pointer, boolean down) { gameX = e.getX(pointer); gameY = e.getY(pointer); listener.game(gameX, gameY, down); }

    @SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent e) {
        int i = e.getActionIndex(), id = e.getPointerId(i);
        if (edit != null) return drag(e, i, id);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                release();
                // and on
            case MotionEvent.ACTION_POINTER_DOWN: {
                TouchControl at = engine.at(e.getX(i), e.getY(i));
                if (at != null && (!onlyMenu || TouchControl.MENU.equals(at.kind))) {
                    engine.down(id, e.getX(i), e.getY(i));
                    if (engine.profile().haptics) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                } else if (gameFinger < 0) { gameFinger = id; game(e, i, true); }
                break;
            }
            case MotionEvent.ACTION_MOVE:
                for (int p = 0; p < e.getPointerCount(); p++) {
                    if (e.getPointerId(p) == gameFinger) game(e, p, true);
                    else engine.move(e.getPointerId(p), e.getX(p), e.getY(p));
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                if (id == gameFinger) { gameFinger = -1; game(e, i, false); }
                TouchControl was = engine.up(id);
                if (was != null && TouchControl.MENU.equals(was.kind) && engine.at(e.getX(i), e.getY(i)) == was) { release(); listener.menu(); return true; }
                break;
            }
            default: release(); return true;   // cancelled
        }
        listener.pad(engine.buttons(), engine.axes());
        redrawIfChanged();
        return true;
    }

    /** Pressed buttons and stick knobs (to a quarter pixel): everything the drawing depends on. */
    private int[] look() {
        TouchProfile p = engine.profile();
        int[] v = new int[p.controls.size() * 3];
        int at = 0;
        for (TouchControl c : p.controls) {
            boolean pressed = engine.pressed(c);
            v[at++] = pressed ? 1 : 0;
            float[] k = pressed && TouchControl.STICK.equals(c.kind) ? engine.knob(c) : null;
            v[at++] = k == null ? 0 : Math.round(k[0] * engine.halfWidth(c) * 0.6f * 4);
            v[at++] = k == null ? 0 : Math.round(k[1] * engine.halfHeight(c) * 0.6f * 4);
        }
        return v;
    }

    /** A touch that changes no control's look (e.g. a finger moving over the game) costs no redraw. */
    private void redrawIfChanged() {
        int[] now = look();
        int[] old = look;
        look = now;
        if (old != null && old.length == now.length && Arrays.equals(old, now)) return;
        if (old == null || old.length != now.length) { invalidate(); return; }
        dirty.setEmpty();
        TouchProfile p = engine.profile();
        float density = getResources().getDisplayMetrics().density;
        for (int i = 0, at = 0; i < p.controls.size(); i++, at += 3) {
            if (old[at] == now[at] && old[at + 1] == now[at + 1] && old[at + 2] == now[at + 2]) continue;
            TouchControl c = p.controls.get(i);
            float x = engine.x(c), y = engine.y(c), w = engine.halfWidth(c), h = engine.halfHeight(c);
            float m = Math.max(w, h) * 0.3f + density * 2;
            dirty.union(x - w - m, y - h - m, x + w + m, y + h + m);
        }
        if (dirty.isEmpty()) invalidate();
        else invalidate((int) Math.floor(dirty.left), (int) Math.floor(dirty.top),
                (int) Math.ceil(dirty.right), (int) Math.ceil(dirty.bottom));
    }

    private boolean drag(MotionEvent e, int i, int id) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                TouchControl c = engine.at(e.getX(i), e.getY(i));
                // Beside the controls a finger scrolls the page in PortHub.
                if (c == null) { dragFinger = edit.selected = -1; listener.edited(); invalidate(); return false; }
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                edit.selected = edit.profile().controls.indexOf(c);
                { dragFinger = id; dragX = e.getX(i) - engine.x(c); dragY = e.getY(i) - engine.y(c); moved = false; }
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                int p = e.findPointerIndex(dragFinger);
                TouchControl c = edit.control();
                if (dragFinger < 0 || p < 0 || c == null) return true;
                float x = e.getX(p) - dragX, y = e.getY(p) - dragY;
                // A tap that wobbles only selects.
                if (!moved && Math.hypot(x - engine.x(c), y - engine.y(c)) < 8 * getResources().getDisplayMetrics().density) return true;
                if (!moved) { edit.begin(); moved = true; }
                edit.moveTo(engine.partX(x), engine.partY(y));
                break;
            }
            case MotionEvent.ACTION_POINTER_UP: if (id == dragFinger) dragFinger = -1; return true;
            case MotionEvent.ACTION_UP: case MotionEvent.ACTION_CANCEL: dragFinger = -1; break;
            default: return true;
        }
        listener.edited();
        invalidate();
        return true;
    }

    @Override protected void onDraw(Canvas canvas) {
        if (edit != null && engine.profile() != edit.profile()) engine.use(edit.profile());
        look = look();
        TouchProfile p = engine.profile();
        for (TouchControl c : p.controls) {
            boolean menu = TouchControl.MENU.equals(c.kind);
            if (!onlyMenu || menu) draw(canvas, c, menu ? Math.max(p.opacity, 0.35f) : p.opacity, engine.pressed(c), edit != null && edit.control() == c);
        }
    }

    private void draw(Canvas canvas, TouchControl c, float opacity, boolean pressed, boolean selected) {
        float x = engine.x(c), y = engine.y(c), w = engine.halfWidth(c), h = engine.halfHeight(c);
        int fill = c.color >= 0 ? 0xFF000000 | c.color : TouchControl.MENU.equals(c.kind) ? MENU : FILL;
        int alpha = Math.round(255 * Math.min(1, pressed ? opacity + 0.25f : opacity));
        boolean stick = TouchControl.STICK.equals(c.kind);
        float corner = c.wide() ? h * 0.5f : w;
        box.set(x - w, y - h, x + w, y + h);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(pressed && !stick ? EDGE : fill);
        paint.setAlpha(stick ? alpha / 2 : alpha);
        canvas.drawRoundRect(box, corner, corner, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(selected ? 4 : 1, h * (selected ? 0.08f : 0.03f)));
        paint.setColor(selected ? SELECTED : EDGE);
        paint.setAlpha(selected ? 255 : alpha);
        canvas.drawRoundRect(box, corner, corner, paint);
        paint.setStyle(Paint.Style.FILL);
        float tx = x, ty = y, text = c.wide() ? h * 0.95f : stick ? w * 0.4f : w * 0.75f;
        if (stick) {
            float[] k = engine.knob(c);
            if (k != null) { tx += k[0] * w * 0.6f; ty += k[1] * w * 0.6f; }
            paint.setColor(fill);
            paint.setAlpha(alpha);
            canvas.drawCircle(tx, ty, w * 0.5f, paint);
        }
        paint.setColor(0xFFFFFFFF);
        paint.setAlpha(Math.min(255, alpha + 60));
        if (TouchControl.DPAD.equals(c.kind) && "+".equals(c.text())) {
            float arm = w * 0.62f, thick = w * 0.17f;
            canvas.drawRect(x - arm, y - thick, x + arm, y + thick, paint);
            canvas.drawRect(x - thick, y - arm, x + thick, y - thick, paint);
            canvas.drawRect(x - thick, y + thick, x + thick, y + arm, paint);
            return;
        }
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setFakeBoldText(true);
        paint.setTextSize(text);
        float wide = paint.measureText(c.text());
        if (wide > w * 1.7f) paint.setTextSize(text * w * 1.7f / wide);
        canvas.drawText(c.text(), tx, ty - (paint.ascent() + paint.descent()) / 2, paint);
    }
}
