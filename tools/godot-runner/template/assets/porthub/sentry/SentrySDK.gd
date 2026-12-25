class_name SentrySDK
## Stands in for the Sentry add-on (crash reports to a game's makers), whose scripts don't load without it. Nothing is collected or sent.

enum Level { LEVEL_DEBUG, LEVEL_INFO, LEVEL_WARNING, LEVEL_ERROR, LEVEL_FATAL }
const LEVEL_DEBUG := Level.LEVEL_DEBUG
const LEVEL_INFO := Level.LEVEL_INFO
const LEVEL_WARNING := Level.LEVEL_WARNING
const LEVEL_ERROR := Level.LEVEL_ERROR
const LEVEL_FATAL := Level.LEVEL_FATAL


static func init(_configuration := Callable()) -> void:
	pass


static func close() -> void:
	pass


static func is_enabled() -> bool:
	return false


static func add_attachment(_attachment = null) -> void:
	pass


static func clear_attachments() -> void:
	pass


static func add_breadcrumb(_breadcrumb = null) -> void:
	pass


static func capture_event(_event = null) -> String:
	return ""


static func capture_feedback(_feedback = null) -> void:
	pass


static func capture_message(_message := "", _level := Level.LEVEL_INFO) -> String:
	return ""


static func create_event() -> SentryEvent:
	return SentryEvent.new()


static func get_last_event_id() -> String:
	return ""


static func set_attribute(_name := "", _value = null) -> void:
	pass


static func remove_attribute(_name := "") -> void:
	pass


static func set_context(_key := "", _value := {}) -> void:
	pass


static func set_tag(_key := "", _value := "") -> void:
	pass


static func set_tags(_tags := {}) -> void:
	pass


static func remove_tag(_key := "") -> void:
	pass


static func set_user(_user = null) -> void:
	pass


static func remove_user() -> void:
	pass


static func start_session() -> void:
	pass


static func end_session() -> void:
	pass
