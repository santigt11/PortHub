class_name SentryBreadcrumb
extends RefCounted
## See SentrySDK.gd.

var message := ""
var category := ""
var type := ""
var level := 1


static func create(text := "") -> SentryBreadcrumb:
	var crumb := SentryBreadcrumb.new()
	crumb.message = text
	return crumb


func set_data(_data := {}) -> void:
	pass
