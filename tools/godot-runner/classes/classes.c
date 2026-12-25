/*
 * Engine classes that a game's add-ons bring on a PC and not on Android. No script can add to Godot's list of classes.
 *
 * Steam: GodotSteam's C# half makes one with ClassDB.Instantiate. Here it's a Node with the runner's steam.gd on it, so the answers are the
 * same as for other games: Steam isn't there, or only what it confirmed to PortHub (see steam.gd).
 * Spine: scenes with a Spine animation don't load at all without its classes. These are empty, so the animation just isn't shown.
 *
 * Everything goes through Godot's own interface by name, so one build fits 4.2 and up.
 */
#include <stdint.h>
#include <string.h>
#include "gdextension_interface.h"

#define NAME_SIZE 8
#define VARIANT_SIZE 24

static GDExtensionClassLibraryPtr library;
static GDExtensionInterfaceStringNameNewWithLatin1Chars name_new;
static GDExtensionInterfaceStringNewWithLatin1Chars string_new;
static GDExtensionInterfaceClassdbConstructObject construct;
static GDExtensionInterfaceObjectSetInstance set_instance;
static GDExtensionInterfaceGlobalGetSingleton singleton;
static GDExtensionInterfaceVariantCall variant_call;
static GDExtensionInterfaceVariantDestroy variant_destroy;
static GDExtensionInterfaceClassdbRegisterExtensionClass2 register_class;
static GDExtensionInterfaceClassdbGetClassTag class_tag;
static GDExtensionInterfaceClassdbUnregisterExtensionClass unregister_class;
static GDExtensionVariantFromTypeConstructorFunc from_object, from_string;

static const struct { const char *name, *parent, *script; } classes[] = {
	{ "Steam", "Node", "res://porthub/steam.gd" },
	{ "SpineSprite", "Node2D", 0 },
	{ "SpineAtlasResource", "Resource", 0 },
	{ "SpineSkeletonFileResource", "Resource", 0 },
	{ "SpineSkeletonDataResource", "Resource", 0 },
	{ "SpineAnimationMix", "Resource", 0 },
};
#define COUNT (sizeof classes / sizeof *classes)

/* Kept for good: Godot takes the names' addresses. */
static uint64_t names[COUNT], parents[COUNT];
static char added[COUNT], an_instance;

static void call(GDExtensionObjectPtr object, const char *method, GDExtensionConstVariantPtr arg, void *ret) {
	uint64_t name;
	name_new(&name, method, 1);
	_Alignas(8) char self[VARIANT_SIZE];
	from_object(self, &object);
	GDExtensionCallError error;
	variant_call(self, &name, &arg, 1, ret, &error);
	variant_destroy(self);
}

static GDExtensionObjectPtr create(void *userdata) {
	size_t which = (size_t)userdata;
	GDExtensionObjectPtr made = construct(&parents[which]);
	set_instance(made, &names[which], &an_instance);
	if (!classes[which].script) return made;
	uint64_t loader, path;
	name_new(&loader, "ResourceLoader", 1);
	string_new(&path, classes[which].script);
	_Alignas(8) char where[VARIANT_SIZE], script[VARIANT_SIZE], none[VARIANT_SIZE];
	from_string(where, &path);
	call(singleton(&loader), "load", where, script);
	call(made, "set_script", script, none);
	variant_destroy(where);
	variant_destroy(script);
	variant_destroy(none);
	return made;
}

static void destroy(void *userdata, GDExtensionClassInstancePtr instance) { (void)userdata; (void)instance; }

static void start(void *userdata, GDExtensionInitializationLevel level) {
	(void)userdata;
	if (level != GDEXTENSION_INITIALIZATION_SCENE) return;
	for (size_t i = 0; i < COUNT; i++) {
		name_new(&names[i], classes[i].name, 1);
		name_new(&parents[i], classes[i].parent, 1);
		if (class_tag(&names[i])) continue; /* the game's own add-on works */
		GDExtensionClassCreationInfo2 info;
		memset(&info, 0, sizeof info);
		info.is_exposed = 1;
		info.create_instance_func = create;
		info.free_instance_func = destroy;
		info.class_userdata = (void *)i;
		register_class(library, &names[i], &parents[i], &info);
		added[i] = 1;
	}
}

static void stop(void *userdata, GDExtensionInitializationLevel level) {
	(void)userdata;
	if (level != GDEXTENSION_INITIALIZATION_SCENE) return;
	for (size_t i = 0; i < COUNT; i++) if (added[i]) unregister_class(library, &names[i]);
}

__attribute__((visibility("default")))
GDExtensionBool porthub_classes(GDExtensionInterfaceGetProcAddress get, GDExtensionClassLibraryPtr lib, GDExtensionInitialization *init) {
	library = lib;
	name_new = (void *)get("string_name_new_with_latin1_chars");
	string_new = (void *)get("string_new_with_latin1_chars");
	construct = (void *)get("classdb_construct_object");
	set_instance = (void *)get("object_set_instance");
	singleton = (void *)get("global_get_singleton");
	variant_call = (void *)get("variant_call");
	variant_destroy = (void *)get("variant_destroy");
	register_class = (void *)get("classdb_register_extension_class2");
	class_tag = (void *)get("classdb_get_class_tag");
	unregister_class = (void *)get("classdb_unregister_extension_class");
	GDExtensionInterfaceGetVariantFromTypeConstructor from = (void *)get("get_variant_from_type_constructor");
	if (!name_new || !string_new || !construct || !set_instance || !singleton || !variant_call || !variant_destroy || !register_class || !unregister_class || !class_tag || !from)
		return 0;
	from_object = from(GDEXTENSION_VARIANT_TYPE_OBJECT);
	from_string = from(GDEXTENSION_VARIANT_TYPE_STRING);
	init->minimum_initialization_level = GDEXTENSION_INITIALIZATION_SCENE;
	init->userdata = 0;
	init->initialize = start;
	init->deinitialize = stop;
	return 1;
}
