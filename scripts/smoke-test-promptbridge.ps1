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
function Invoke-Tool([string] $Name, [hashtable] $Arguments = @{})
{
    $answer = Invoke-Mcp 'tools/call' @{ name = $Name; arguments = $Arguments }
    if ($answer.isError) { throw "${Name}: $($answer.content[0].text)" }
    $answer.content[0].text | ConvertFrom-Json -AsHashtable
}

function Get-Counts { (Invoke-Tool 'read_blocks' $area).counts }

if ($server -eq 'none') { Write-Host 'Passed'; return }

# Building, high up in the air and undone at the end.
$area = @{ from = 990, 200, 990; to = 1015, 215, 1015; counts_only = $true }
$volume = 26 * 16 * 26
Assert-Equal $volume (Get-Counts)['minecraft:air'] 'air before building'

$house = Invoke-Tool 'place_blocks' @{ shapes = @(
        @{ shape = 'box'; block = 'minecraft:stone'; from = 1000, 200, 1000; to = 1009, 205, 1009; fill = 'hollow' }
        @{ shape = 'line'; block = 'minecraft:oak_fence'; from = 995, 200, 995; to = 997, 200, 995 }
        @{ shape = 'blocks'; block = 'minecraft:chest{Items:[{Slot:0b,id:"minecraft:diamond",Count:3b,count:3}]}'; positions = @(, @(1002, 201, 1002)) }
        @{ shape = 'blocks'; block = 'minecraft:wall_torch[facing=west]'; positions = @(, @(999, 202, 1004)) }
        @{ shape = 'pattern'; from = 1012, 200, 1000; palette = @{ g = 'minecraft:gold_block'; d = 'minecraft:dirt' }; layers = @(@('ggg', 'g g'), @(, ' d')) }
    ) }
Assert-Equal 'done' $house.status 'edit status'
$counts = Get-Counts
Assert-Equal 344 $counts['minecraft:stone'] 'stone in the hollow box'
Assert-Equal 5 $counts['minecraft:gold_block'] 'gold in the pattern'
Assert-Equal 1 $counts['minecraft:oak_fence[east=true,north=false,south=false,waterlogged=false,west=true]'] 'joined fence'

$fence = Invoke-Tool 'read_blocks' @{ from = 995, 200, 995; to = 998, 201, 995 }
Assert-Equal '0 1 2 3' $fence.layers[0].rows[0] 'row of the fence'
$surface = Invoke-Tool 'read_surface' @{ from = 1000, 1000; to = 1013, 1000 }
Assert-Equal '205*10' $surface.heights[0].Split(' ')[0] 'roof height'

Invoke-Tool 'place_blocks' @{ shapes = @(@{ shape = 'box'; block = 'minecraft:glass'; from = 999, 200, 999; to = 1010, 206, 1010 }) } | Out-Null
Assert-Equal 1008 (Get-Counts)['minecraft:glass'] 'glass over everything'
Assert-Equal 'undone' (Invoke-Tool 'undo_edit').status 'first undo'
$again = Get-Counts
foreach ($name in $counts.Keys) { if ($again[$name] -ne $counts[$name]) { throw "undo: $name was $($counts[$name]) and is $($again[$name])" } }
Assert-Equal $counts.Count $again.Count 'kinds of blocks after undo'
$chest = (Invoke-Tool 'run_commands' @{ commands = @('data get block 1002 201 1002 Items[0].id') }).results[0]
Assert-Equal $true ([bool] ($chest.output -match 'minecraft:diamond')) 'chest contents after undo'
Assert-Equal 'undone' (Invoke-Tool 'undo_edit').status 'second undo'
Assert-Equal $volume (Get-Counts)['minecraft:air'] 'air after undoing everything'

$answer = Invoke-Mcp 'tools/call' @{ name = 'place_blocks'; arguments = @{ shapes = @(@{ shape = 'box'; block = 'minecraft:nope'; from = 0, 0, 0; to = 1, 1, 1 }) } }
Assert-Equal $true $answer.isError 'an unknown block is refused'

$results = (Invoke-Tool 'run_commands' @{ commands = '/time set 6000', 'time query daytime', 'nonsense', 'execute if block 1000 200 1000 minecraft:stone' }).results
Assert-Equal $true $results[0].success '/time set'
Assert-Equal 6000 $results[0].result 'result of /time set, counted once'
Assert-Equal $true ($results[1].output[0] -match '\d+') 'output of time query'
Assert-Equal $false $results[2].success 'an unknown command fails'
Assert-Equal $true ($results[2].output.Count -gt 0) 'and says why'
Assert-Equal $false $results[3].success 'a condition that is not met fails'
Invoke-Tool 'run_commands' @{ commands = 'forceload add 1000 1000', 'summon minecraft:armor_stand 1000 200 1000 {NoGravity:1b,Tags:["smoke"]}' } | Out-Null
$results = (Invoke-Tool 'run_commands' @{ commands = 'kill @e[tag=smoke]', 'kill @e[tag=smoke]', 'forceload remove 1000 1000' }).results
Assert-Equal $true $results[0].success 'summoned entity found'
Assert-Equal $false $results[1].success 'and gone after kill'
Write-Host 'Passed'
