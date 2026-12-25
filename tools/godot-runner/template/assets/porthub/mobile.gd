extends Node
## What desktop games need on a phone, besides the frame rate limit PortHub sets and telling it that the game got going.
##
## Controllers: Godot takes an Xbox controller's triggers on Android for half of a longer way, so a released one reads -1 and a half pressed
## one 0. Games that only look at how far it is from 0 then see it held down. The entries here are Godot's own, with the triggers as they are.
##
## Shadows: every light with shadows draws the scene again, up to six times. Only the few nearest to the camera keep theirs, and lamps that
## shine all around use two pictures instead of six. A light gets its shadows back when the camera comes near. It starts with four, and takes
## one fewer each time the graphics chip stays too slow for a second and a half. Godot's OpenGL renderer only knows the six.
##
## See-through things: Godot's mobile renderer ignores GeometryInstance3D.transparency and would draw what a game hides that way. In games
## made for the other renderer, a thing that's more than half see-through isn't drawn, and otherwise it's solid. The game's own settings stay as they are.
##
## Loading: some games ask for many scenes at once, and Godot's loading threads then wait for each other for good. Those that the recipe names
## (GodotSpec.loadFirst) are loaded here one by one. This script comes last of the autoloads, so it's ready just before the first scene.

const XBOX := ["35623965373264386238353433656138", "050000005e040000e0020000ffff3f80", "33356661323266333733373865656366", "050000005e040000e00200000ffe3f00",
	"050000005e040000e0020000ffff3f00", "58626f7820576972656c65737320436f", "050000005e040000e00200000ffe3f80", "36616131643361333337396261666433",
	"050000005e040000fd020000ffff3f00", "050000005e04000091020000ff073f80", "34356136633366613530316338376136", "050000005e04000091020000ff073f00"]
const XBOX_BUTTONS := ",Xbox Controller,a:b0,b:b1,back:b4,misc1:b15,dpdown:b12,dpleft:b13,dpright:b14,dpup:b11,guide:b5,leftshoulder:b9,leftstick:b7," \
	+ "lefttrigger:a4,leftx:a0,lefty:a1,rightshoulder:b10,rightstick:b8,righttrigger:a5,rightx:a2,righty:a3,start:b6,x:b2,y:b3,platform:Android,"

const CHECKED_PER_FRAME := 200
const CHECK_EVERY := 0.5
const RUNS_AFTER := 5.0  # seconds
const SLOW_MS := 24.0  # about 40 frames a second

var _known := []  # of GeometryInstance3D, but untyped: Godot looks into what's put in a typed array, and crashes on a thing that's gone
var _used := {}  # those that have been see-through at least once -> hidden now
var _next := 0
var _lights := {}  # light -> whether its shadows were switched off here
var _keep := 4
var _hide := true
var _opengl := RenderingServer.get_rendering_device() == null
var _wait := 0.0
var _ran := 0.0
var _slow := 0  # checks in a row
var _loaded := []  # kept until the game has them


func _ready() -> void:
	process_mode = Node.PROCESS_MODE_ALWAYS
	process_priority = 1000  # after the game's own changes
	for id in XBOX:
		Input.remove_joy_mapping(id)  # the first entry counts
		Input.add_joy_mapping(id + XBOX_BUTTONS, true)
	var fps := OS.get_environment("PORTHUB_FPS").to_int()
	if fps > 0:
		Engine.max_fps = fps
	RenderingServer.viewport_set_measure_render_time(get_tree().root.get_viewport_rid(), true)
	const RENDERER := "rendering/renderer/rendering_method"
	_hide = ProjectSettings.get_setting(RENDERER) == "forward_plus" and ProjectSettings.get_setting_with_override(RENDERER) != "forward_plus"
	get_tree().node_added.connect(_added)
	_find(get_tree().root)
	_load_first()


func _load_first() -> void:
	var what: PackedStringArray = str(ProjectSettings.get_setting("porthub/load_first", "")).split("/")
	var list = get_tree().root.get_node_or_null(what[0]) if what.size() == 3 else null
	if list == null:
		return
	list = list.get(what[1])
	var things: Array = list.values() if list is Dictionary else list if list is Array else []
	var line := RenderingServer.canvas_item_create()
	RenderingServer.canvas_item_set_parent(line, get_tree().root.world_2d.canvas)
	RenderingServer.canvas_item_set_z_index(line, RenderingServer.CANVAS_ITEM_Z_MAX)
	for i in things.size():
		RenderingServer.canvas_item_clear(line)
		ThemeDB.fallback_font.draw_string(line, Vector2(40, 80), "Loading %d of %d" % [i + 1, things.size()], HORIZONTAL_ALIGNMENT_LEFT, -1, 32)
		RenderingServer.force_draw()
		var path = things[i].get(what[2]) if things[i] is Object or things[i] is Dictionary else null
		if path is String and ResourceLoader.exists(path):
			_loaded.append(load(path))
	RenderingServer.free_rid(line)
	print("PortHub: loaded %d of %d first" % [_loaded.size(), things.size()])


func _find(node: Node) -> void:
	_added(node)
	for child in node.get_children(true):
		_find(child)


func _added(node: Node) -> void:
	if node is Light3D:
		_lights[node] = false
		if node is OmniLight3D:
			node.omni_shadow_mode = OmniLight3D.SHADOW_CUBE if _opengl else OmniLight3D.SHADOW_DUAL_PARABOLOID
		_wait = 0.0
	if node is GeometryInstance3D and _hide:
		_known.append(node)
		if node.transparency > 0.0:
			_used[node] = false
			_show(node)


func _show(node: GeometryInstance3D) -> void:
	var hide_it := node.transparency > 0.5
	if hide_it:
		RenderingServer.instance_set_visible(node.get_instance(), false)  # each frame: Godot shows it again when its parents change
	elif _used[node]:
		RenderingServer.instance_set_visible(node.get_instance(), node.is_visible_in_tree())
	_used[node] = hide_it


func _measure() -> void:
	var gpu := RenderingServer.viewport_get_measured_render_time_gpu(get_tree().root.get_viewport_rid())
	# Its time alone isn't enough: the chip also takes longer when it has clocked itself down because it's fast enough.
	var wanted := minf(Engine.max_fps, 60.0) if Engine.max_fps > 0 else 60.0
	_slow = _slow + 1 if gpu > SLOW_MS and Engine.get_frames_per_second() < wanted * 0.75 else 0
	if _slow >= 3 and _keep > 0 and not _lights.is_empty():
		_slow = 0
		_keep -= 1
		print("PortHub: %.0f ms a frame, shadows for %d lights" % [gpu, _keep])


func _shadows() -> void:
	var camera := get_viewport().get_camera_3d()
	if camera == null:
		return
	var wanted := []
	for light in _lights.keys():
		if not is_instance_valid(light):
			_lights.erase(light)
		elif (light.shadow_enabled or _lights[light]) and light.is_visible_in_tree():
			# The sun reaches everywhere. Of the others, one whose light nearly reaches the camera counts as near.
			var reach: float = light.omni_range if light is OmniLight3D else light.spot_range if light is SpotLight3D else INF
			wanted.append([light.global_position.distance_to(camera.global_position) - reach if reach < INF else -INF, light])
	wanted.sort_custom(func(a, b): return a[0] < b[0])
	for i in wanted.size():
		var light: Light3D = wanted[i][1]
		light.shadow_enabled = i < _keep
		_lights[light] = i >= _keep


func _process(delta: float) -> void:
	if _ran < RUNS_AFTER:
		_ran += minf(delta, 0.1)
		if _ran >= RUNS_AFTER:
			_loaded.clear()
			DirAccess.remove_absolute(OS.get_environment("PORTHUB_STARTING"))
	_wait -= delta
	if _wait <= 0.0:
		_wait = CHECK_EVERY
		_measure()
		_shadows()
	for node in _used.keys():
		if is_instance_valid(node):
			_show(node)
		else:
			_used.erase(node)
	# The others are looked at in turn, so a big scene costs little.
	for i in mini(CHECKED_PER_FRAME, _known.size()):
		_next = _next % _known.size()
		var node = _known[_next]
		if not is_instance_valid(node):
			var last = _known.pop_back()
			if _known.is_empty():
				return
			if _next < _known.size():
				_known[_next] = last  # looked at next: it may be gone too
			continue
		if node.transparency > 0.0 and not _used.has(node):
			_used[node] = false
			_show(node)
		_next += 1
