#!/usr/bin/env bash
# Claude Code hook: reports this session's state to the Claude Usage Android widget.
#
# Claude Code runs it for several hook events (see ../hooks/hooks.json) and passes the event
# as JSON on stdin. The script maps the event to a state and POSTs a small JSON message to
# the phone's UnifiedPush URL (ntfy), which wakes the app: the widget light turns red
# (working), yellow (needs input) or green (ready), and the app may notify.
#
# Configuration (first one set wins):
#   CLAUDE_WIDGET_URL             push URL shown in the app (Claude Code status > Copy URL)
#   ~/.claude/claude-widget-url   the same URL in a file, one line
# Optional:
#   CLAUDE_WIDGET_HOST       device name shown on the phone (default: hostname)
#   CLAUDE_WIDGET_NOTIFY=0   update the light only, never notify (e.g. in Termux on the phone)
#   CLAUDE_WIDGET_TOKEN      bearer token, for a self-hosted ntfy that requires auth
#   CLAUDE_WIDGET_PROJECT=0  don't send the project (folder) name
#
# Only the state, host, project folder name and Claude's short notification text are sent.
# Prompts, tool input and file contents never leave the computer.
#
# Runs for every tool call, so it uses bash builtins only (process starts are slow in Git Bash
# on Windows): the one external command is curl, in the background, and only on a change.
# Works in Git Bash (Windows), Termux, Linux and macOS (bash 3.2+). Always exits 0 so it never
# gets in Claude Code's way.

IFS= read -r -d '' input
url=${CLAUDE_WIDGET_URL:-}
if [[ -z $url && -r $HOME/.claude/claude-widget-url ]]; then
    read -r url < "$HOME/.claude/claude-widget-url"
    url=${url//[[:space:]]/}
fi
[[ -n $url ]] || exit 0

# Top-level string field from the hook JSON (these are plain strings; no jq needed).
field() {
    local re="\"$1\"[[:space:]]*:[[:space:]]*\"(([^\"\\\\]|\\\\.)*)\""
    if [[ $input =~ $re ]]; then REPLY=${BASH_REMATCH[1]}; else REPLY=""; fi
}

field hook_event_name; event=$REPLY
field session_id; session=${REPLY//[^A-Za-z0-9_-]/}
[[ -n $session ]] || exit 0

# Last state sent for this session, so repeated events (every tool call) send nothing.
dir="${TMPDIR:-/tmp}/claude-widget"
[[ -d $dir ]] || mkdir -p "$dir" 2>/dev/null
statefile="$dir/$session"
last=""
[[ -r $statefile ]] && read -r last < "$statefile"

message=""
case $event in
    SessionStart)
        state=idle ;;
    UserPromptSubmit)
        state=working ;;
    PostToolUse|PostToolUseFailure)
        # A tool ran, so a permission prompt or question was answered: back to work. Only
        # from "waiting": these hooks run async and must not undo a later Stop.
        [[ $last == waiting ]] || exit 0
        state=working ;;
    PreToolUse)
        # Matched to AskUserQuestion / ExitPlanMode in hooks.json: Claude asks the user.
        [[ $last == working ]] || exit 0
        state=waiting
        field tool_name
        if [[ $REPLY == ExitPlanMode ]]; then message="Plan ready for review"; else message="Claude has a question"; fi ;;
    PermissionRequest)
        state=waiting
        field tool_name; message="Permission to use $REPLY" ;;
    Notification)
        field notification_type
        case $REPLY in
            idle_prompt)
                # Claude finished about a minute ago. Fixes the light after an interrupted
                # turn, where Stop doesn't run.
                [[ $last == done || $last == idle ]] && exit 0
                state=idle ;;
            auth_*|elicitation_complete|elicitation_response|agent_completed|quota_*|plugin_notification)
                exit 0 ;;
            *)
                # permission_prompt, elicitation_dialog, agent_needs_input, ...
                state=waiting
                field message; message=$REPLY ;;
        esac ;;
    Stop)
        state=done ;;
    StopFailure)
        state=done
        message="Stopped by an error" ;;
    SessionEnd)
        state=ended ;;
    *)
        exit 0 ;;
esac

# Done and idle are both green, so idle after done sends nothing.
[[ $state == "$last" || ( $state == idle && $last == done ) ]] && exit 0
if [[ $state == ended ]]; then
    rm -f "$statefile"
else
    printf '%s\n' "$state" > "$statefile" 2>/dev/null
fi

# Values for our JSON: no control characters, quotes and backslashes escaped, 200 chars max.
esc() {
    local s=${1//[$'\001'-$'\037']/}
    s=${s:0:200}
    s=${s//\\/\\\\}
    REPLY=${s//\"/\\\"}
}

host=${CLAUDE_WIDGET_HOST:-${HOSTNAME:-}}
[[ -n $CLAUDE_WIDGET_HOST || $host != localhost || -z ${TERMUX_VERSION:-} ]] || host=termux
host=${host%%.*}

project=""
if [[ ${CLAUDE_WIDGET_PROJECT:-1} != 0 ]]; then
    # Last folder of cwd: C:\\a\\b (escaped in the JSON) or /a/b.
    bs='\'
    field cwd; project=${REPLY//"$bs"/\/}; project=${project%/}; project=${project##*/}
fi

# Undo JSON escapes in Claude's message (\" \\ \n); esc re-escapes what's needed.
message=${message//\\n/ }; message=${message//\\\"/\"}; message=${message//\\\\/\\}

notify=true
[[ ${CLAUDE_WIDGET_NOTIFY:-1} == 0 ]] && notify=false

if [[ -n ${EPOCHREALTIME:-} ]]; then
    ts=${EPOCHREALTIME//[^0-9]/}; ts=${ts:0:13}
else
    ts="$(date +%s)000"
fi

esc "$host"; host=$REPLY
esc "$project"; project=$REPLY
esc "$message"; message=$REPLY
body="{\"v\":1,\"session\":\"$session\",\"host\":\"$host\",\"project\":\"$project\",\"state\":\"$state\",\"message\":\"$message\",\"notify\":$notify,\"ts\":$ts}"

# Background: the hook returns at once; ts lets the app order messages that arrive late.
headers=(-H "Content-Type: application/json")
[[ -n ${CLAUDE_WIDGET_TOKEN:-} ]] && headers+=(-H "Authorization: Bearer $CLAUDE_WIDGET_TOKEN")
curl -fsS -m 10 "${headers[@]}" --data-binary "$body" "$url" >/dev/null 2>&1 </dev/null &
exit 0
