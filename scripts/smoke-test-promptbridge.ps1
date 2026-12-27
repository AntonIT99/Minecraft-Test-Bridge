<#
.SYNOPSIS
Checks a running PromptBridge development client or server.

.EXAMPLE
./scripts/smoke-test-promptbridge.ps1 -Module neoforge-1.21.1 -Side server
#>
param(
    [ValidateSet('neoforge-1.21.1', 'forge-1.20.1')]
    [string] $Module = 'neoforge-1.21.1',
    [ValidateSet('client', 'server')]
    [string] $Side = 'client',
    # Expect the client to be inside a single-player world.
    [switch] $InWorld
)

$ErrorActionPreference = 'Stop'
$root = Join-Path (Split-Path $PSScriptRoot -Parent) promptbridge
$ports = Get-Content "$root/$Module/gradle.properties" -Raw | ConvertFrom-StringData
$base = "http://127.0.0.1:$($ports["${Side}_port"])"
$config = Get-Content "$root/$Module/run/$Side/config/promptbridge.properties" -Raw | ConvertFrom-StringData
$auth = @{ Authorization = "Bearer $($config.token)" }

function Assert-Equal($Expected, $Actual, [string] $What)
{
    if ($Expected -ne $Actual) { throw "${What}: expected '$Expected', got '$Actual'" }
    Write-Host "ok  $What = $Actual"
}

function Get-Status([string] $Path, [hashtable] $Headers)
{
    (Invoke-WebRequest "$base$Path" -Headers $Headers -SkipHttpErrorCheck -TimeoutSec 15).StatusCode
}

Assert-Equal 401 (Get-Status '/health' @{}) 'status without a token'
Assert-Equal 403 (Get-Status '/health' ($auth + @{ Host = 'example.com' })) 'status with a foreign Host'

$health = Invoke-RestMethod "$base/health" -Headers $auth
Assert-Equal ($Module -split '-')[1] $health.minecraft 'Minecraft version'

$server = if ($Side -eq 'server') { 'dedicated' } elseif ($InWorld) { 'integrated' } else { 'none' }
$capabilities = Invoke-RestMethod "$base/capabilities" -Headers $auth
Assert-Equal ($Side -eq 'client') $capabilities.client 'client capability'
Assert-Equal $server $capabilities.server 'server capability'

# The development edition's endpoints must not exist here.
foreach ($path in '/quit', '/world', '/leave', '/input') { Assert-Equal 404 (Get-Status $path $auth) "status of $path" }

$state = Invoke-RestMethod "$base/state" -Headers $auth
Assert-Equal ($Side -eq 'client') ($null -ne $state.client) 'client state present'
Assert-Equal ([bool] $InWorld) ($null -ne $state.player) 'player present'
Assert-Equal ($server -ne 'none') ($null -ne $state.server) 'server state present'
if ($state.server) { Assert-Equal $true ($state.server.dimensions -contains 'minecraft:overworld') 'overworld loaded' }

function Invoke-Mcp([string] $Method, [hashtable] $Params = @{})
{
    $version = '2026-07-28'
    $Params._meta = @{ 'io.modelcontextprotocol/protocolVersion' = $version; 'io.modelcontextprotocol/clientCapabilities' = @{} }
    $headers = $auth + @{ 'MCP-Protocol-Version' = $version; 'Mcp-Method' = $Method }
    if ($Params.name) { $headers['Mcp-Name'] = $Params.name }
    $body = @{ jsonrpc = '2.0'; id = 1; method = $Method; params = $Params } | ConvertTo-Json -Depth 8
    (Invoke-RestMethod "$base/mcp" -Method Post -Headers $headers -ContentType 'application/json' -Body $body -TimeoutSec 15).result
}

$tools = (Invoke-Mcp 'tools/list').tools.name
Assert-Equal ($Side -eq 'client') ($tools -contains 'run_action') 'MCP offers run_action'
$answer = Invoke-Mcp 'tools/call' @{ name = 'get_state'; arguments = @{} }
Assert-Equal $false $answer.isError 'MCP get_state failed'
$mcpState = $answer.content[0].text | ConvertFrom-Json
Assert-Equal ([bool] $InWorld) ($null -ne $mcpState.player) 'MCP player present'
if ($Side -eq 'client')
{
    $answer = Invoke-Mcp 'tools/call' @{ name = 'run_action'; arguments = @{ name = 'no-such-action' } }
    Assert-Equal $true $answer.isError 'MCP reports an unknown action'
}
Write-Host 'Passed'
