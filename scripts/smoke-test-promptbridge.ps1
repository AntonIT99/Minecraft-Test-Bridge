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
Write-Host 'Passed'
