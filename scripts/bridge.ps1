<#
.SYNOPSIS
Drives a Minecraft development client that is running the Test Bridge.

.DESCRIPTION
One thin wrapper around the bridge's HTTP endpoints, so a session does not need curl quoting rules.
Every call prints the JSON answer and exits non-zero when the bridge refuses.

Extra arguments are key=value pairs and become query parameters, so anything the bridge grows later
works here without a change to this script. For `command`, a bare argument is the command itself.

.EXAMPLE
./scripts/bridge.ps1 health
./scripts/bridge.ps1 world preset=flat gamemode=creative recreate=true
./scripts/bridge.ps1 wait ticks=40
./scripts/bridge.ps1 command "time set noon"
./scripts/bridge.ps1 screenshot name=noon.png
./scripts/bridge.ps1 state sources=demo
./scripts/bridge.ps1 quit
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory, Position = 0)]
    [ValidateSet('health', 'state', 'sources', 'command', 'screenshot', 'action', 'input', 'wait', 'world', 'leave', 'quit')]
    [string] $Endpoint,

    [Parameter(Position = 1, ValueFromRemainingArguments)]
    [string[]] $Arguments,

    [int] $Port = $(if ($env:TESTBRIDGE_PORT) { [int] $env:TESTBRIDGE_PORT } else { 9876 }),
    [string] $Token = $env:TESTBRIDGE_TOKEN,
    [int] $TimeoutSec = 240,

    # Print the raw response text instead of re-formatted JSON.
    [switch] $Raw
)

$ErrorActionPreference = 'Stop'

# GET for the read-only endpoints, POST for everything that changes the game.
$readOnly = @('health', 'state', 'sources')
$method = if ($readOnly -contains $Endpoint) { 'GET' } else { 'POST' }

$query = [ordered] @{}
$bare = @()
foreach ($argument in $Arguments) {
    if ($argument -match '^([A-Za-z][A-Za-z0-9_]*)=(.*)$') {
        $query[$Matches[1]] = $Matches[2]
    }
    else {
        $bare += $argument
    }
}

if ($bare.Count -gt 0) {
    switch ($Endpoint) {
        'command' { $query['command'] = ($bare -join ' ') }
        'action' { $query['name'] = $bare[0] }
        default { throw "Unexpected argument '$($bare[0])'; use key=value pairs" }
    }
}

$pairs = foreach ($key in $query.Keys) {
    '{0}={1}' -f [uri]::EscapeDataString($key), [uri]::EscapeDataString([string] $query[$key])
}
$url = "http://127.0.0.1:$Port/$Endpoint"
if ($pairs) { $url += '?' + ($pairs -join '&') }

$headers = @{}
if ($Token) { $headers['X-TestBridge-Token'] = $Token }

try {
    $response = Invoke-WebRequest -Uri $url -Method $method -Headers $headers -TimeoutSec $TimeoutSec -UseBasicParsing
    if ($Raw) { $response.Content }
    else { $response.Content | ConvertFrom-Json | ConvertTo-Json -Depth 12 }
}
catch {
    # The bridge answers errors as JSON too; showing that body is far more useful than the
    # WebException's own message.
    $body = $null
    if ($_.ErrorDetails.Message) { $body = $_.ErrorDetails.Message }
    elseif ($_.Exception.Response) {
        $stream = $_.Exception.Response.GetResponseStream()
        $body = (New-Object System.IO.StreamReader($stream)).ReadToEnd()
    }
    if ($body) { Write-Error "$Endpoint failed: $body" -ErrorAction Continue }
    else { Write-Error "$Endpoint failed: $($_.Exception.Message)" -ErrorAction Continue }
    exit 1
}
