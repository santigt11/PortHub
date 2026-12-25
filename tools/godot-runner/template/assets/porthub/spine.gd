extends ResourceFormatLoader
## Loads Spine's files as empty ones, for games whose Spine add-on isn't there on Android (see classes.c). Their animations aren't shown.

const TYPES := {"spatlas": "SpineAtlasResource", "spjson": "SpineSkeletonFileResource", "spskel": "SpineSkeletonFileResource"}


func _get_recognized_extensions() -> PackedStringArray:
	return PackedStringArray(TYPES.keys())


func _handles_type(type: StringName) -> bool:
	return String(type) in TYPES.values()


func _get_resource_type(path: String) -> String:
	return TYPES.get(path.get_extension().to_lower(), "")


func _load(path: String, _original: String, _threads: bool, _cache: int) -> Variant:
	return ClassDB.instantiate(_get_resource_type(path))
