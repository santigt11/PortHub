class_name SentryUser
extends RefCounted
## See SentrySDK.gd.

var id := ""
var username := ""
var email := ""
var ip_address := ""


func infer_ip_address() -> void:
	pass


func generate_new_id() -> void:
	pass


func is_user_empty() -> bool:
	return true
