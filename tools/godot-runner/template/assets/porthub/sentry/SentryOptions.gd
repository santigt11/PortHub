class_name SentryOptions
extends RefCounted
## See SentrySDK.gd.

var dsn := ""
var release := ""
var dist := ""
var environment := ""
var debug := false
var diagnostic_level := 0
var sample_rate := 1.0
var traces_sample_rate := 0.0
var max_breadcrumbs := 100
var send_default_pii := false
var attach_log := false
var attach_screenshot := false
var attach_scene_tree := false
var auto_session_tracking := false
var app_hang_tracking := false
var enable_app_hang_tracking := false
var enable_logs := false
var enable_metrics := false
var logger_enabled := false
var logger_event_mask := 0
var logger_breadcrumb_mask := 0
var logger_log_mask := 0
var logger_include_source := false
var logger_include_variables := false
var logger_messages_as_breadcrumbs := false
var before_send := Callable()
var before_send_feedback := Callable()
var before_send_log := Callable()
var before_capture_screenshot := Callable()
