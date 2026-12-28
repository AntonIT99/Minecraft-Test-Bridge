<#
.SYNOPSIS
Checks a running, bridged development client end to end.

.DESCRIPTION
Start the client first, in another terminal:

    ./gradlew :neoforge-1.21.1:runClientBridge     (port 9876)
    ./gradlew :forge-1.20.1:runClientBridge        (port 9877, so pass -Port 9877)

then run this. It waits for the client, creates a flat world, runs a command, proves the command
took effect by comparing a number before and after, writes a screenshot, reads a state source and
calls an action registered through the public API, and quits the client.

Every step asserts. A green run means the bridge works; a red one names the step that failed.

.PARAMETER KeepClient
Leave the client running at the end instead of quitting it.
#>
[CmdletBinding()]
param(
    [int] $Port = 9876,
    [string] $Token = $env:TESTBRIDGE_TOKEN,
    [int] $StartTimeoutSec = 300,
    [switch] $KeepClient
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
