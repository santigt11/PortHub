class_name SentryEvent
extends RefCounted
## See SentrySDK.gd.

var id := ""
var message := ""
var timestamp = null
var platform := ""
var level := 0
var logger := ""
var release := ""
var dist := ""
var environment := ""


func get_exception_count() -> int:
	return 0


func get_exception_value(_index := 0) -> String:
	return ""


func set_exception_value(_index := 0, _value := "") -> void:
	pass


func is_crash() -> bool:
	return false


func get_context(_key := "") -> Dictionary:
	return {}


func set_context(_key := "", _value := {}) -> void:
	pass


func remove_context(_key := "") -> void:
	pass


func set_extra(_key := "", _value = null) -> void:
	pass


func remove_extra(_key := "") -> void:
	pass


func set_fingerprint(_fingerprint := PackedStringArray()) -> void:
	pass


func get_tag(_key := "") -> String:
	return ""


func set_tag(_key := "", _value := "") -> void:
	pass


func remove_tag(_key := "") -> void:
	pass
