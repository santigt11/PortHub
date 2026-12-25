extends Node
## Stands in for discord-rpc-gd, which shows on Discord what the player is doing. It has the same names and shows nothing: there's no
## Discord to reach from a game on Android. Only used for games that come with that add-on (GodotBuilder).

signal activity_join
signal activity_join_request
signal activity_spectate
signal overlay_toggle
signal relationship_init
signal updated_relationship

var app_id := 0
var state := ""
var details := ""
var large_image := ""
var large_image_text := ""
var small_image := ""
var small_image_text := ""
var start_timestamp := 0
var end_timestamp := 0
var party_id := ""
var current_party_size := 0
var max_party_size := 0
var match_secret := ""
var join_secret := ""
var spectate_secret := ""
var is_public_party := false
var instanced := false

func refresh() -> void:
	pass

func clear(_a = null) -> void:
	pass

func unclear() -> void:
	pass

func run_callbacks() -> void:
	pass

func debug() -> void:
	pass

func get_is_discord_working() -> bool:
	return false

func is_discord_working() -> bool:
	return false

func get_is_overlay_enabled() -> bool:
	return false

func get_is_overlay_locked() -> bool:
	return true

func get_current_user() -> Dictionary:
	return {}

func get_all_relationships() -> Array:
	return []

func register_command(_a = null) -> void:
	pass

func register_steam(_a = null) -> void:
	pass
