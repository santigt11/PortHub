extends Node
## Opens the game's pack, for Godot 4.6 and later: their player takes no pack from outside the app on its command line, and no script to run
## first. The app has the game's settings (GodotBuilder), which list this script before the game's own. What Godot has already looked for by
## now, and couldn't find without the pack, is loaded here.


func _init() -> void:
	# Godot only makes this folder on a PC. Godot Mod Loader, which some games include, crashes without it.
	DirAccess.make_dir_recursive_absolute("user://logs")
	var pack := OS.get_environment("PORTHUB_PACK")
	if not ProjectSettings.load_resource_pack(pack, false):
		OS.alert("The game's file couldn't be opened: " + pack)
		OS.delay_msec(5000)  # Android shows the message meanwhile. Godot would start over and over.
		OS.kill(OS.get_process_id())
		return
	for path in _setting("internationalization/locale/translations", PackedStringArray()):
		var translation := load(path) as Translation
		if translation:
			TranslationServer.add_translation(translation)
	var buses := _resource("audio/buses/default_bus_layout") as AudioBusLayout
	if buses:
		AudioServer.set_bus_layout(buses)
	var pointer := _resource("display/mouse_cursor/custom_image") as Texture2D
	if pointer:
		Input.set_custom_mouse_cursor(pointer, Input.CURSOR_ARROW, _setting("display/mouse_cursor/custom_image_hotspot", Vector2.ZERO))


func _enter_tree() -> void:
	_main_loop()
	var root := get_tree().root
	var theme := _resource("gui/theme/custom") as Theme
	if theme and root.theme == null:
		root.theme = theme
	var environment := _resource("rendering/environment/defaults/default_environment") as Environment
	if environment and root.find_world_3d().fallback_environment == null:
		root.find_world_3d().fallback_environment = environment


## Some games have a main loop of their own, a script on Godot's. It can only be read now; Godot started without it (GodotBuilder).
func _main_loop() -> void:
	var name = ProjectSettings.get_setting("application/run/main_loop_type", "SceneTree")
	for known in ProjectSettings.get_global_class_list():
		if known["class"] == name:
			var script := load(known["path"]) as Script
			if script and script.can_instantiate():
				get_tree().set_script(script)


func _setting(setting: String, otherwise: Variant) -> Variant:
	return ProjectSettings.get_setting_with_override(setting) if ProjectSettings.has_setting(setting) else otherwise


func _resource(setting: String) -> Resource:
	var path = _setting(setting, "")
	return load(path) if path is String and path != "" and ResourceLoader.exists(path) else null
