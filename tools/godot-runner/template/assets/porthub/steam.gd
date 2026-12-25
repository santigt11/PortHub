extends Node
## Stands in for GodotSteam, for games made with a Godot that has Steam built in. It has the same names, and always answers that
## Steam isn't there: nobody is signed in, nothing is unlocked, sent or found.
##
## Games that close without Steam are the exception, and only when Steam itself has confirmed to PortHub, for the account the player signed in
## with, that they have this game (SteamAnswer in tools/bridge). Then Steam is there, for this game only. There's still no name, achievement or
## anything online.

# Games use these with and without the enum's name.
enum LeaderboardDataRequest { LEADERBOARD_DATA_REQUEST_GLOBAL, LEADERBOARD_DATA_REQUEST_GLOBAL_AROUND_USER, LEADERBOARD_DATA_REQUEST_FRIENDS, LEADERBOARD_DATA_REQUEST_USERS }
enum LeaderboardSortMethod { LEADERBOARD_SORT_METHOD_NONE, LEADERBOARD_SORT_METHOD_ASCENDING, LEADERBOARD_SORT_METHOD_DESCENDING }
enum LeaderboardDisplayType { LEADERBOARD_DISPLAY_TYPE_NONE, LEADERBOARD_DISPLAY_TYPE_NUMERIC, LEADERBOARD_DISPLAY_TYPE_TIME_SECONDS, LEADERBOARD_DISPLAY_TYPE_TIME_MILLISECONDS }
enum FloatingGamepadTextInputMode { FLOATING_GAMEPAD_TEXT_INPUT_MODE_SINGLE_LINE, FLOATING_GAMEPAD_TEXT_INPUT_MODE_MULTIPLE_LINES, FLOATING_GAMEPAD_TEXT_INPUT_MODE_EMAIL, FLOATING_GAMEPAD_TEXT_INPUT_MODE_NUMERIC }

const RESULT_OK := 1
const STEAM_API_INIT_RESULT_OK := 0

const AVATAR_SMALL := 1
const AVATAR_MEDIUM := 2
const AVATAR_LARGE := 3

const LEADERBOARD_DATA_REQUEST_GLOBAL := 0
const LEADERBOARD_DATA_REQUEST_GLOBAL_AROUND_USER := 1
const LEADERBOARD_DATA_REQUEST_FRIENDS := 2

const LOBBY_DISTANCE_FILTER_CLOSE := 0
const LOBBY_DISTANCE_FILTER_DEFAULT := 1
const LOBBY_DISTANCE_FILTER_FAR := 2
const LOBBY_DISTANCE_FILTER_WORLDWIDE := 3

const LOBBY_TYPE_PRIVATE := 0
const LOBBY_TYPE_FRIENDS_ONLY := 1
const LOBBY_TYPE_PUBLIC := 2
const LOBBY_TYPE_INVISIBLE := 3

const P2P_SEND_UNRELIABLE := 0
const P2P_SEND_UNRELIABLE_NO_DELAY := 1
const P2P_SEND_RELIABLE := 2
const P2P_SEND_RELIABLE_WITH_BUFFERING := 3

const CHAT_ROOM_ENTER_RESPONSE_SUCCESS := 1
const CHAT_ROOM_ENTER_RESPONSE_DOESNT_EXIST := 2
const CHAT_ROOM_ENTER_RESPONSE_NOT_ALLOWED := 3
const CHAT_ROOM_ENTER_RESPONSE_FULL := 4
const CHAT_ROOM_ENTER_RESPONSE_ERROR := 5
const CHAT_ROOM_ENTER_RESPONSE_BANNED := 6
const CHAT_ROOM_ENTER_RESPONSE_LIMITED := 7
const CHAT_ROOM_ENTER_RESPONSE_CLAN_DISABLED := 8
const CHAT_ROOM_ENTER_RESPONSE_COMMUNITY_BAN := 9
const CHAT_ROOM_ENTER_RESPONSE_MEMBER_BLOCKED_YOU := 10
const CHAT_ROOM_ENTER_RESPONSE_YOU_BLOCKED_MEMBER := 11

const CHAT_MEMBER_STATE_CHANGE_ENTERED := 1
const CHAT_MEMBER_STATE_CHANGE_LEFT := 2
const CHAT_MEMBER_STATE_CHANGE_DISCONNECTED := 4
const CHAT_MEMBER_STATE_CHANGE_KICKED := 8
const CHAT_MEMBER_STATE_CHANGE_BANNED := 16

signal avatar_loaded
signal current_stats_received
signal join_requested
signal leaderboard_find_result
signal leaderboard_score_uploaded
signal leaderboard_scores_downloaded
signal lobby_chat_update
signal lobby_created
signal lobby_joined
signal lobby_match_list
signal overlay_toggled
signal p2p_session_connect_fail
signal p2p_session_request
signal persona_state_change
signal user_stats_received
signal user_stats_stored

var current_steam_id := 0

## The game Steam confirmed, or 0.
var _app := OS.get_environment("PORTHUB_STEAM").to_int()

func steamInit(_a = null, _b = null) -> Dictionary:
	if _app > 0:
		return {"status":1,"verbal":"Steamworks active."}
	return {"status":2,"verbal":"Steam isn't available on this device."}

func steamInitEx(_a = null, _b = null) -> Dictionary:
	if _app > 0:
		return {"status":STEAM_API_INIT_RESULT_OK,"verbal":"Steamworks active."}
	return steamInit()

func get_steam_init_result() -> Dictionary:
	return steamInitEx()

## Without Steam running, Steam's own library says yes here, and the game closes. It also does for another game than the one confirmed.
func restartAppIfNecessary(app = null) -> bool:
	return _app == 0 or int(app) != _app

func isSubscribed() -> bool:
	return _app > 0

func isSubscribedApp(app = null) -> bool:
	return _app > 0 and int(app) == _app

## The answer PortHub got covers both of these, without saying which it was.
func isSubscribedFromFamilySharing() -> bool:
	return false

func isSubscribedFromFreeWeekend() -> bool:
	return false

func getCurrentGameLanguage() -> String:
	return ""

func getAvailableGameLanguages() -> String:
	return ""

func showFloatingGamepadTextInput(_a = null, _b = null, _c = null, _d = null, _e = null) -> bool:
	return false

func dismissFloatingGamepadTextInput() -> bool:
	return false

func requestUserStats(_a = null) -> void:
	pass

func setStatInt(_a = null, _b = null) -> bool:
	return false

func setStatFloat(_a = null, _b = null) -> bool:
	return false

func getStatInt(_a = null) -> int:
	return 0

func getStatFloat(_a = null) -> float:
	return 0.0

func indicateAchievementProgress(_a = null, _b = null, _c = null) -> bool:
	return false

func run_callbacks() -> void:
	pass

func isSteamRunning() -> bool:
	return _app > 0

func isSteamRunningOnSteamDeck() -> bool:
	return false

func loggedOn() -> bool:
	return _app > 0

func getAppID() -> int:
	return _app

func getPersonaState() -> int:
	return 0

func requestCurrentStats() -> bool:
	return false

func getSubscribedItems(_a = null) -> Array:
	return []

func getItemInstallInfo(_a = null) -> Dictionary:
	return {}

func getSteamID() -> int:
	return 0

func getPersonaName() -> String:
	return ""

func getFriendPersonaName(_a = null) -> String:
	return ""

func getPlayerAvatar(_a = null, _b = null) -> void:
	pass

func getServerRealTime() -> int:
	return int(Time.get_unix_time_from_system())

func activateGameOverlayToStore(_a = null, _b = null) -> void:
	pass

func activateGameOverlayToWebPage(_a = null, _b = null) -> void:
	pass

func getAchievement(_a = null) -> Dictionary:
	return {"ret":false,"achieved":false}

func setAchievement(_a = null) -> bool:
	return false

func clearAchievement(_a = null) -> bool:
	return false

func storeStats() -> bool:
	return false

func findLeaderboard(_a = null) -> void:
	pass

func findOrCreateLeaderboard(_a = null, _b = null, _c = null) -> void:
	pass

func getLeaderboardName(_a = null) -> String:
	return ""

func setLeaderboardDetailsMax(_a = null) -> int:
	return 0

func getLeaderboardEntryCount(_a = null) -> int:
	return 0

func uploadLeaderboardScore(_a = null, _b = null, _c = null, _d = null) -> void:
	pass

func downloadLeaderboardEntries(_a = null, _b = null, _c = null, _d = null) -> void:
	pass

func createLobby(_a = null, _b = null) -> void:
	pass

func joinLobby(_a = null) -> void:
	pass

func leaveLobby(_a = null) -> void:
	pass

func requestLobbyList() -> void:
	pass

func addRequestLobbyListDistanceFilter(_a = null) -> void:
	pass

func addRequestLobbyListResultCountFilter(_a = null) -> void:
	pass

func getLobbyData(_a = null, _b = null) -> String:
	return ""

func setLobbyData(_a = null, _b = null, _c = null) -> bool:
	return false

func getLobbyOwner(_a = null) -> int:
	return 0

func getLobbyMemberByIndex(_a = null, _b = null) -> int:
	return 0

func getNumLobbyMembers(_a = null) -> int:
	return 0

func setLobbyJoinable(_a = null, _b = null) -> bool:
	return false

func setLobbyMemberLimit(_a = null, _b = null) -> bool:
	return false

func setLobbyType(_a = null, _b = null) -> bool:
	return false

func activateGameOverlayInviteDialog(_a = null) -> void:
	pass

func allowP2PPacketRelay(_a = null) -> bool:
	return false

func acceptP2PSessionWithUser(_a = null) -> bool:
	return false

func closeP2PSessionWithUser(_a = null) -> bool:
	return false

func getAvailableP2PPacketSize(_a = null) -> int:
	return 0

func readP2PPacket(_a = null, _b = null) -> Dictionary:
	return {}

func sendP2PPacket(_a = null, _b = null, _c = null, _d = null) -> bool:
	return false
