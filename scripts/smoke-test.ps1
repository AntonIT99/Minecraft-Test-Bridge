<#
.SYNOPSIS
Checks a running, bridged development client end to end.

.DESCRIPTION
Start the client first, in another terminal:

    ./gradlew :neoforge-1.21.1:runClientBridge     (port 9876)
    ./gradlew :forge-1.20.1:runClientBridge        (port 9877, so pass -Port 9877)

then run this. It waits for the client, creates a flat world, runs a command, proves the command
took effect by comparing a number before and after, writes a screenshot, reads a state source,
calls an action registered through the public API, plays and works the screens with the agent tools,
and quits the client.

Every step asserts. A green run means the bridge works; a red one names the step that failed.

.PARAMETER KeepClient
Leave the client running at the end instead of quitting it.

.PARAMETER Remote
The client runs on another computer behind a tunnel, so its pictures are not files here.
#>
[CmdletBinding()]
param(
    [int] $Port = 9876,
    [string] $Token = $env:TESTBRIDGE_TOKEN,
    [int] $StartTimeoutSec = 300,
    [switch] $KeepClient,
    [switch] $Remote
)

$ErrorActionPreference = 'Stop'
$script:failures = 0
$headers = @{}
if ($Token) { $headers['X-TestBridge-Token'] = $Token }
$base = "http://127.0.0.1:$Port"

function Invoke-Bridge
{
    param([string] $Path, [string] $Method = 'GET', [hashtable] $Query = @{}, [int] $TimeoutSec = 240)

    $pairs = foreach ($key in $Query.Keys)
    {
        '{0}={1}' -f [uri]::EscapeDataString($key), [uri]::EscapeDataString([string] $Query[$key])
    }
    $url = "$base/$Path"
    if ($pairs) { $url += '?' + ($pairs -join '&') }
    $response = Invoke-WebRequest -Uri $url -Method $Method -Headers $headers -TimeoutSec $TimeoutSec -UseBasicParsing
    return $response.Content | ConvertFrom-Json
}

# Calls a tool as an agent does, and returns its answer. A refusal is an error with the bridge's reason.
function Invoke-Tool
{
    param([string] $Name, [hashtable] $Arguments = @{})

    # The older protocol, because it needs no more than this one header.
    $body = @{ jsonrpc = '2.0'; id = 1; method = 'tools/call'; params = @{ name = $Name; arguments = $Arguments } } | ConvertTo-Json -Depth 8
    $answer = (Invoke-RestMethod "$base/mcp" -Method Post -Headers ($headers + @{ 'MCP-Protocol-Version' = '2025-11-25' }) -ContentType 'application/json' -Body $body -TimeoutSec 240).result
    $text = @($answer.content | Where-Object type -eq 'text')[0].text
    if ($answer.isError) { throw "$Name`: $text" }
    return $text | ConvertFrom-Json
}

function Test-Step
{
    param([string] $Name, [scriptblock] $Body)

    try
    {
        $detail = & $Body
        Write-Host ("  PASS  {0}{1}" -f $Name, $(if ($detail) { " - $detail" } else { '' })) -ForegroundColor Green
    }
    catch
    {
        $script:failures++
        # The bridge says why it refused in the body; the exception only knows the status code.
        $reason = if ($_.ErrorDetails.Message) { $_.ErrorDetails.Message } else { $_.Exception.Message }
        Write-Host ("  FAIL  {0} - {1}" -f $Name, $reason) -ForegroundColor Red
    }
}

Write-Host "Test Bridge smoke test against $base" -ForegroundColor Cyan

# 1. Wait for the client. /health answers while Minecraft is still loading, which is what makes
#    this a wait rather than a guess.
$deadline = (Get-Date).AddSeconds($StartTimeoutSec)
$health = $null
while ((Get-Date) -lt $deadline)
{
    try
    {
        $health = Invoke-Bridge -Path 'health' -TimeoutSec 5
        if ($health.clientReady) { break }
    }
    catch { }
    Start-Sleep -Milliseconds 500
}
if (-not $health -or -not $health.clientReady)
{
    Write-Host "  FAIL  the client did not become ready within $StartTimeoutSec s" -ForegroundColor Red
    exit 1
}
Write-Host ("  PASS  client ready - bridge {0}, endpoints: {1}" -f $health.version, ($health.endpoints -join ' ')) -ForegroundColor Green

# Every step from here on changes the game, and the last one quits it. The port may belong to someone
# else's client, such as one on another computer behind a tunnel; only this repository's has the demo.
if ((Invoke-Bridge -Path 'sources').actions -notcontains 'demo.echo')
{
    Write-Host "  FAIL  the client on port $Port is not the one of this repository; nothing was changed in it" -ForegroundColor Red
    exit 1
}

Test-Step 'POST /world creates a flat world' {
    $result = Invoke-Bridge -Path 'world' -Method POST -Query @{
        name = 'testbridge-smoke'; preset = 'flat'; gamemode = 'creative'; difficulty = 'peaceful'; recreate = 'true'; seed = '1'
    }
    if (-not $result.ok) { throw 'not ok' }
    "outcome=$($result.outcome)"
}

Test-Step 'the world and the player are there' {
    Invoke-Bridge -Path 'wait' -Method POST -Query @{ ticks = '60' } | Out-Null
    $state = Invoke-Bridge -Path 'state'
    if (-not $state.world) { throw 'no world in state' }
    if (-not $state.player) { throw 'no player in state' }
    "dimension=$($state.world.dimension) gameMode=$($state.player.gameMode) y=$($state.player.position[1])"
}

$before = (Invoke-Bridge -Path 'state').world.dayTime

Test-Step 'POST /command changes the world' {
    Invoke-Bridge -Path 'command' -Method POST -Query @{ command = 'time set noon' } | Out-Null
    Invoke-Bridge -Path 'wait' -Method POST -Query @{ ticks = '20' } | Out-Null
    $after = (Invoke-Bridge -Path 'state').world.dayTime
    # The measured proof that the command arrived: noon is day time 6000, plus the handful of
    # ticks the world has run since. Comparing against an exact 6000 would be comparing against a
    # world that is not allowed to move.
    $intoDay = $after % 24000
    if ($intoDay -lt 6000 -or $intoDay -gt 6100) { throw "dayTime is $after, expected just past 6000 within the day (was $before)" }
    "dayTime $before -> $after"
}

Test-Step 'POST /screenshot writes a PNG' {
    $result = Invoke-Bridge -Path 'screenshot' -Method POST -Query @{ name = 'smoke-test.png' }
    if ($Remote) { return "$($result.width)x$($result.height), $($result.file) on the other computer" }
    if (-not (Test-Path -LiteralPath $result.file)) { throw "no file at $($result.file)" }
    $size = (Get-Item -LiteralPath $result.file).Length
    if ($size -lt 1024) { throw "the file is only $size bytes" }
    "$($result.width)x$($result.height), $size bytes, $($result.file)"
}

Test-Step 'GET /sources lists what the extension API registered' {
    $sources = Invoke-Bridge -Path 'sources'
    if ($sources.stateSources -notcontains 'demo') { throw "no demo state source: $($sources.stateSources -join ',')" }
    if ($sources.actions -notcontains 'demo.echo') { throw "no demo.echo action: $($sources.actions -join ',')" }
    "stateSources=$($sources.stateSources -join ',') actions=$($sources.actions -join ',')"
}

Test-Step 'a registered state source contributes to GET /state' {
    $state = Invoke-Bridge -Path 'state' -Query @{ sources = 'demo'; vanilla = 'false' }
    if (-not $state.sources.demo) { throw 'the demo source is missing from the response' }
    if (-not $state.sources.demo.onClientThread) { throw 'the source did not run on the client thread' }
    if ($null -ne $state.sources.demo.numberShapes[0]) { throw 'NaN should have been written as null' }
    'ran on the client thread; NaN came through as null'
}

Test-Step 'POST /action runs a registered action' {
    $result = Invoke-Bridge -Path 'action' -Method POST -Query @{ name = 'demo.echo'; text = 'hello bridge' }
    if ($result.result.echo -ne 'hello bridge') { throw "echo was '$($result.result.echo)'" }
    if (-not $result.result.onClientThread) { throw 'the action did not run on the client thread' }
    'echoed on the client thread'
}

Test-Step 'POST /mcp runs the same action for an agent' {
    $version = '2026-07-28'
    $body = @{
        jsonrpc = '2.0'; id = 1; method = 'tools/call'
        params = @{
            name = 'run_action'; arguments = @{ name = 'demo.echo'; parameters = @{ text = 'hello agent' } }
            _meta = @{ 'io.modelcontextprotocol/protocolVersion' = $version; 'io.modelcontextprotocol/clientCapabilities' = @{} }
        }
    } | ConvertTo-Json -Depth 8
    $mcpHeaders = $headers + @{ 'MCP-Protocol-Version' = $version; 'Mcp-Method' = 'tools/call'; 'Mcp-Name' = 'run_action' }
    $answer = (Invoke-RestMethod "$base/mcp" -Method Post -Headers $mcpHeaders -ContentType 'application/json' -Body $body -TimeoutSec 30).result
    $text = $answer.content[0].text
    if ($answer.isError) { throw $text }
    $echo = ($text | ConvertFrom-Json).result.echo
    if ($echo -ne 'hello agent') { throw "echo was '$echo'" }
    'echoed through run_action'
}

Test-Step 'an unknown endpoint is a 404, not a prefix match' {
    try
    {
        Invoke-Bridge -Path 'statexyz' -TimeoutSec 10 | Out-Null
        throw 'the bridge answered /statexyz'
    }
    catch
    {
        if ($_.Exception.Response.StatusCode.value__ -ne 404) { throw "status was $($_.Exception.Response.StatusCode.value__)" }
    }
    'refused'
}

Test-Step 'POST /input opens a container and clicks its GUI' {
    foreach ($command in @('fill -1 99 -1 1 99 3 minecraft:stone', 'setblock 0 100 2 minecraft:chest', 'tp @s 0.5 100 0.5 0 28')) {
        Invoke-Bridge -Path 'command' -Method POST -Query @{ command = $command } | Out-Null
    }
    Invoke-Bridge -Path 'wait' -Method POST -Query @{ ticks = '20' } | Out-Null
    $use = Invoke-Bridge -Path 'input' -Method POST -Query @{ action = 'use_block' }
    if (-not $use.handled -or $use.block[2] -ne 2) { throw 'the chest did not receive the interaction' }
    Invoke-Bridge -Path 'wait' -Method POST -Query @{ ticks = '10' } | Out-Null
    $client = (Invoke-Bridge -Path 'state').client
    if ($client.screen -notlike '*.ContainerScreen') { throw "the client opened $($client.screen) instead of a chest" }
    $width = [Math]::Ceiling($client.window.width / $client.window.guiScale)
    $height = [Math]::Ceiling($client.window.height / $client.window.guiScale)
    $x = [Math]::Floor(($width - 176) / 2) + 16
    $y = [Math]::Floor(($height - 168) / 2) + 26
    $clicked = Invoke-Bridge -Path 'input' -Method POST -Query @{ action = 'click'; screen = $client.screen; x = $x; y = $y }
    if (-not $clicked.handled) { throw 'the chest screen did not handle the click' }
    'used the chest and clicked its first slot'
}

# From here on the agent tools, on the screen that the click above left open.
Test-Step 'ui_close closes the chest, and a stale snapshot is refused' {
    $chest = Invoke-Tool 'ui_state'
    if ($chest.screen -ne 'ContainerScreen') { throw "the client shows $($chest.screen)" }
    $closed = Invoke-Tool 'ui_close' @{ snapshot = $chest.snapshot; wait_for = 'none' }
    if ($closed.screen) { throw "the client still shows $($closed.screen)" }
    try { Invoke-Tool 'ui_close' @{ snapshot = $chest.snapshot } | Out-Null; $refused = $false } catch { $refused = $_.Exception.Message -like '*snapshot*' }
    if (-not $refused) { throw 'the old snapshot was accepted' }
    'closed, then refused'
}

Test-Step 'press_key, ui_click and ui_type fill in the search of the creative inventory' {
    $inventory = Invoke-Tool 'press_key' @{ key = 'e' }
    if ($inventory.screen -ne 'CreativeModeInventoryScreen') { throw "E opened $($inventory.screen)" }
    # The compass tab at the right end of the upper row, which is no widget.
    $searchX = ($inventory.gui_width - 195) / 2 + 180
    $searchY = ($inventory.gui_height - 136) / 2 - 15
    $search = Invoke-Tool 'ui_click' @{ snapshot = $inventory.snapshot; x = $searchX; y = $searchY }
    $typed = Invoke-Tool 'ui_type' @{ text = 'stone' }
    if (-not $typed.handled) { throw 'the search did not take the text' }
    $typed = Invoke-Tool 'ui_type' @{ text = 'diamond'; replace = $true }
    $field = @($typed.widgets | Where-Object value)[0]
    if ($field.value -ne 'diamond') { throw "the search holds '$($field.value)'" }
    $scrolled = Invoke-Tool 'ui_scroll' @{ snapshot = $typed.snapshot; x = $typed.gui_width / 2; y = $typed.gui_height / 2; notches = -1 }
    "searched for $($field.value); scrolling handled: $($scrolled.handled)"
}

Test-Step 'ui_hover and ui_capture show a tooltip' {
    $state = Invoke-Tool 'ui_state'
    $x = ($state.gui_width - 195) / 2 + 17
    $y = ($state.gui_height - 136) / 2 + 26
    Invoke-Tool 'ui_hover' @{ snapshot = $state.snapshot; x = $x; y = $y } | Out-Null
    Invoke-Tool 'wait_ticks' @{ ticks = 4 } | Out-Null
    $plain = Invoke-Tool 'ui_capture' @{ name = 'smoke-tooltip.png'; width = 320 }
    $shifted = Invoke-Tool 'ui_capture' @{ name = 'smoke-tooltip-shift.png'; width = 320; shift = $true }
    if ($plain.distinct_colors -lt 10 -or $shifted.distinct_colors -lt 10) { throw 'a picture is empty' }
    "look at $($plain.file)"
}

Test-Step 'escape closes the inventory' {
    $state = Invoke-Tool 'press_key' @{ key = 'escape' }
    if ($state.screen) { throw "the client still shows $($state.screen)" }
    'no screen'
}

Test-Step 'turn_view and hold_key turn and move the player' {
    Invoke-Tool 'run_commands' @{ commands = @('fill -8 99 -8 8 99 8 minecraft:stone', 'fill -8 100 -8 8 103 8 minecraft:air', 'tp @p 0.5 100 -5.5 0 0') } | Out-Null
    Invoke-Tool 'wait_ticks' @{ ticks = 10 } | Out-Null
    $turned = Invoke-Tool 'turn_view' @{ yaw = 30; pitch = 10 }
    if ([Math]::Abs($turned.yaw - 30) -gt 0.5 -or [Math]::Abs($turned.pitch - 10) -gt 0.5) { throw "turned to $($turned.yaw), $($turned.pitch)" }
    Invoke-Tool 'turn_view' @{ yaw = -30 } | Out-Null
    $from = (Invoke-Bridge -Path 'state').player.position[2]
    Invoke-Tool 'hold_key' @{ binding = 'key.forward'; down = $true } | Out-Null
    Invoke-Tool 'wait_ticks' @{ ticks = 10 } | Out-Null
    Invoke-Tool 'hold_key' @{ binding = 'key.forward'; down = $false } | Out-Null
    Invoke-Tool 'wait_ticks' @{ ticks = 10 } | Out-Null
    $to = (Invoke-Bridge -Path 'state').player.position[2]
    Invoke-Tool 'wait_ticks' @{ ticks = 10 } | Out-Null
    $rest = (Invoke-Bridge -Path 'state').player.position[2]
    if ($to - $from -lt 1) { throw "walked from $from to $to" }
    if ([Math]::Abs($rest - $to) -gt 0.05) { throw "still walking after the release: $to, then $rest" }
    'walked {0:0.0} blocks and stopped' -f ($to - $from)
}

Test-Step 'mouse_button breaks a block' {
    Invoke-Tool 'run_commands' @{ commands = @('tp @p 0.5 100 0.5 0 0', 'setblock 0 101 3 minecraft:glass') } | Out-Null
    Invoke-Tool 'wait_ticks' @{ ticks = 10 } | Out-Null
    Invoke-Tool 'mouse_button' @{ button = 'left'; down = $true } | Out-Null
    Invoke-Tool 'wait_ticks' @{ ticks = 4 } | Out-Null
    Invoke-Tool 'mouse_button' @{ button = 'left'; down = $false } | Out-Null
    Invoke-Tool 'wait_ticks' @{ ticks = 4 } | Out-Null
    $check = Invoke-Tool 'run_commands' @{ commands = @('execute if block 0 101 3 minecraft:air') }
    if (-not $check.results[0].success) { throw 'the block is still there' }
    'the glass is gone'
}

Test-Step 'interact_entity mounts a horse' {
    Invoke-Tool 'run_commands' @{ commands = @('summon minecraft:horse 3 100 0 {Tame:1b,NoAI:1b,Tags:["smoke"]}') } | Out-Null
    Invoke-Tool 'wait_ticks' @{ ticks = 10 } | Out-Null
    $used = Invoke-Tool 'interact_entity' @{ entity = 'minecraft:horse'; tag = 'smoke' }
    if (-not $used.handled) { throw 'the horse did not take the interaction' }
    Invoke-Tool 'wait_ticks' @{ ticks = 5 } | Out-Null
    $check = Invoke-Tool 'run_commands' @{ commands = @('execute as @p on vehicle if entity @s[type=minecraft:horse]', 'ride @p dismount', 'kill @e[type=minecraft:horse,tag=smoke]') }
    if (-not $check.results[0].success) { throw 'the player does not ride it' }
    'riding'
}

Test-Step 'leave_world and open_world go there and back' {
    Invoke-Tool 'leave_world' | Out-Null
    if ((Invoke-Bridge -Path 'state').world) { throw 'the world is still loaded' }
    $state = Invoke-Tool 'open_world' @{ name = 'testbridge-smoke' }
    if (-not $state.in_world) { throw "not in the world; the client shows $($state.screen)" }
    'back in the world'
}

Test-Step 'POST /leave goes back to the title screen' {
    Invoke-Bridge -Path 'leave' -Method POST | Out-Null
    Invoke-Bridge -Path 'wait' -Method POST -Query @{ ticks = '10' } | Out-Null
    $state = Invoke-Bridge -Path 'state'
    if ($state.world) { throw 'the world is still loaded' }
    if ($state.client.screen -notlike '*.TitleScreen') { throw "the client shows $($state.client.screen)" }
    'no world, title screen'
}

Test-Step 'POST /world opens an existing world' {
    $result = Invoke-Bridge -Path 'world' -Method POST -Query @{ name = 'testbridge-smoke' }
    if ($result.outcome -ne 'opened') { throw "outcome was $($result.outcome)" }
    Invoke-Bridge -Path 'wait' -Method POST -Query @{ ticks = '20' } | Out-Null
    if (-not (Invoke-Bridge -Path 'state').world) { throw 'no world in state' }
    'outcome=opened'
}

if (-not $KeepClient)
{
    Test-Step 'POST /quit ends the client' {
        Invoke-Bridge -Path 'quit' -Method POST -Query @{ save = 'true' } | Out-Null
        $deadline = (Get-Date).AddSeconds(60)
        while ((Get-Date) -lt $deadline)
        {
            try { Invoke-Bridge -Path 'health' -TimeoutSec 2 | Out-Null }
            catch { return 'the client is gone' }
            Start-Sleep -Milliseconds 500
        }
        throw 'the client was still answering after 60 s'
    }
}

Write-Host ''
if ($script:failures -eq 0)
{
    Write-Host 'All steps passed.' -ForegroundColor Green
    exit 0
}
Write-Host "$script:failures step(s) failed." -ForegroundColor Red
exit 1
