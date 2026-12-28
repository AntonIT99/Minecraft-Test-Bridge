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
    $body = @{ jsonrpc = '2.0'; id = 1; method = $Method; params = $Params } | ConvertTo-Json -Depth 20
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

# A wall with a painting and a frame, copied as its mirror image, repeated, cleared and undone.
$wall = @{ from = 1000, 200, 1000; to = 1004, 203, 1001 }
$decorated = Invoke-Tool 'place_blocks' @{
    origin = 1000, 200, 1000
    shapes = @(
        @{ shape = 'box'; block = 'minecraft:stone'; from = 0, 0, 0; to = 4, 3, 0 }
        @{ shape = 'blocks'; block = 'minecraft:oak_stairs[facing=east]'; positions = @(, @(0, 4, 0)); repeat = @{ times = 3; step = 1, 1, 0 } }
    )
    entities = @(
        @{ entity = 'minecraft:painting'; position = 1, 1, 1; facing = 'south'; nbt = '{variant:"minecraft:sea"}' }
        @{ entity = 'minecraft:item_frame'; position = 4, 1, 1; facing = 'south'; item = 'minecraft:clock' }
        @{ entity = 'minecraft:item_frame'; position = 4, 6, 1; facing = 'south' }
    )
}
Assert-Equal 2 $decorated.entitiesPlaced 'painting and frame placed'
Assert-Equal 1 @($decorated.notPlaced).Count 'a frame without a wall is reported'
Assert-Equal 3 (Get-Counts)['minecraft:oak_stairs[facing=east,half=bottom,shape=straight,waterlogged=false]'] 'repeated stairs'
$copy = Invoke-Tool 'place_blocks' @{ shapes = @(@{ shape = 'copy'; from = 1000, 200, 1000; to = 1004, 206, 1001; target = 1010, 200, 1000; mirror = 'x' }) }
Assert-Equal 2 $copy.entitiesPlaced 'decorations copied'
$there = Invoke-Tool 'read_blocks' @{ from = 1010, 200, 1000; to = 1014, 206, 1001 }
# The painting covers 1001 and 1002, so its image covers 1012 and 1013, and it hangs from the left one.
Assert-Equal '1010 1012' ((@($there.decorations).ForEach({ $_.position[0] }) | Sort-Object) -join ' ') 'place of the mirrored decorations'
Assert-Equal $true ([bool] ($there.palette -match 'oak_stairs\[facing=west')) 'stairs mirrored too'
$cleared = Invoke-Tool 'place_blocks' @{ remove_decorations = $wall }
Assert-Equal 2 $cleared.decorationsRemoved 'decorations removed'
Assert-Equal 'undone' (Invoke-Tool 'undo_edit').status 'undo of the removal'
Assert-Equal 2 @((Invoke-Tool 'read_blocks' $wall).decorations).Count 'decorations back'
Assert-Equal 'undone' (Invoke-Tool 'undo_edit').status 'undo of the copy'
Assert-Equal 'undone' (Invoke-Tool 'undo_edit').status 'undo of the wall'
Assert-Equal $volume (Get-Counts)['minecraft:air'] 'air after undoing the decorated walls'
Assert-Equal 0 @((Invoke-Tool 'read_blocks' $wall).decorations | Where-Object { $_ }).Count 'no decorations left'

Assert-Equal ($Side -eq 'client') ($tools -contains 'take_picture') 'MCP offers take_picture'
if ($Side -eq 'client')
{
    $eye = $mcpState.player.position
    $view = @{ from = ($eye[0] + 6), ($eye[1] + 6), ($eye[2] + 6); look_at = $eye; width = 320 }
    $picture = (Invoke-Mcp 'tools/call' @{ name = 'take_picture'; arguments = $view }).content[1]
    Assert-Equal 'image/png' $picture.mimeType 'picture type'
    $png = [Convert]::FromBase64String($picture.data)
    Assert-Equal 320 ($png[18] * 256 + $png[19]) 'picture width'
    $view.from = ($eye[0] + 5000), $eye[1], $eye[2]
    Assert-Equal $true (Invoke-Mcp 'tools/call' @{ name = 'take_picture'; arguments = $view }).isError 'a camera out of range is refused'
}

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

# A battle on a platform in the sky, whose winner is certain.
Invoke-Tool 'run_commands' @{ commands = @('forceload add 990 990 1015 1015') } | Out-Null
Invoke-Tool 'place_blocks' @{ shapes = @(
        @{ shape = 'box'; block = 'minecraft:glass'; from = 990, 200, 990; to = 1015, 203, 1015; fill = 'walls' }
        @{ shape = 'box'; block = 'minecraft:stone'; from = 990, 200, 990; to = 1015, 200, 1015 }
    ) } | Out-Null
$giants = Invoke-Tool 'spawn_squad' @{ squad = 'smoke-giants'; position = 1002.5, 201, 994.5; members = @(@{ entity = 'minecraft:iron_golem'; count = 2 }) }
Assert-Equal 2 $giants.squads[0].alive 'golems spawned'
$birds = Invoke-Tool 'spawn_squad' @{ squad = 'smoke-birds'; position = 1002.5, 201, 1010.5; formation = 'line'; members = @(@{ entity = 'minecraft:chicken'; count = 3 }) }
Assert-Equal 'minecraft:chicken' $birds.cannotFight[0] 'harmless mobs are named'
$armed = Invoke-Tool 'spawn_squad' @{ squad = 'smoke-armed'; side = 'smoke-birds'; position = 994.5, 201, 1010.5; members = @(@{ entity = 'minecraft:villager'; equipment = @{ mainhand = 'minecraft:iron_sword' } }) }
$armedWith = (Invoke-Tool 'run_commands' @{ commands = @('execute if entity @e[tag=squad.smoke-armed,nbt={HandItems:[{id:"minecraft:iron_sword"}]}]') }).results[0]
Assert-Equal $true $armedWith.success 'equipment given'
$refused = Invoke-Mcp 'tools/call' @{ name = 'command_squads'; arguments = @{ squads = @('smoke-nobody'); order = 'hold' } }
Assert-Equal $true $refused.isError 'an unknown squad is refused'
$battle = Invoke-Tool 'command_squads' @{ squads = @('smoke-giants'); order = 'attack'; target = 'smoke-birds' }
if ($battle.note) { Write-Host 'The game is paused: skipping the battle' }
else
{
    $deadline = (Get-Date).AddSeconds(40)
    do
    {
        Start-Sleep -Milliseconds 500
        $squads = @{}
        foreach ($squad in (Invoke-Tool 'get_squads').squads) { $squads[$squad.squad] = $squad }
    }
    until ($squads['smoke-birds'].situation -eq 'destroyed' -or (Get-Date) -gt $deadline)
    Assert-Equal 3 $squads['smoke-birds'].lost 'birds lost'
    Assert-Equal 1 $squads['smoke-armed'].alive 'the squad nobody was sent against'
    Invoke-Tool 'command_squads' @{ squads = @('smoke-giants'); order = 'move'; position = 1010.5, 201, 994.5 } | Out-Null
    $deadline = (Get-Date).AddSeconds(30)
    do { Start-Sleep -Milliseconds 500; $squad = (Invoke-Tool 'get_squads').squads.Where({ $_.squad -eq 'smoke-giants' })[0] }
    until ($squad.situation -eq 'in position' -or (Get-Date) -gt $deadline)
    Assert-Equal 'in position' $squad.situation 'golems moved'
}
# A scene on the same platform, filmed near the player.
$eye = if ($Side -eq 'client') { $mcpState.player.position } else { 0, 100, 0 }
$scene = @{
    camera = @(@{ duration = 3; look_at = $eye; path = @(@{ position = ($eye[0] + 6), ($eye[1] + 6), $eye[2] }, @{ position = $eye[0], ($eye[1] + 6), ($eye[2] + 6); fov = 40 }) })
    actors = @(@{ name = 'Smoke'; entity = 'minecraft:chicken'; position = 1000.5, 201, 1000.5; actions = @(@{ at = 0; do = 'walk'; path = @(, @(1005.5, 201, 1000.5)); speed = 5 }, @{ at = 2; do = 'say'; text = 'Cluck' }) })
    cues = @(@{ at = 1; commands = @('setblock 1010 202 1012 minecraft:stone') })
    after = @('setblock 1010 202 1012 minecraft:air')
}
Assert-Equal $true (Invoke-Mcp 'tools/call' @{ name = 'save_scene'; arguments = @{ name = 'smoke'; scene = @{ camera = @(@{ paht = @() }) } } }).isError 'a misspelt key is refused'
$saved = Invoke-Tool 'save_scene' @{ name = 'smoke'; scene = $scene }
Assert-Equal 'smoke' $saved.saved 'scene saved'
Assert-Equal $null $saved.warnings 'without warnings'
if ($Side -eq 'client')
{
    $stills = (Invoke-Mcp 'tools/call' @{ name = 'preview_scene'; arguments = @{ name = 'smoke'; times = 0, 2.5; width = 640 } }).content[1]
    Assert-Equal 'image/png' $stills.mimeType 'preview type'
}
Assert-Equal $true (Invoke-Tool 'play_scene' @{ name = 'smoke' }).playing 'scene playing'
Assert-Equal $true (Invoke-Mcp 'tools/call' @{ name = 'play_scene'; arguments = @{ name = 'smoke' } }).isError 'one scene at a time'
Start-Sleep -Milliseconds 1700
$results = (Invoke-Tool 'run_commands' @{ commands = 'execute if entity @e[tag=scene.actor,x=1005.5,y=201,z=1000.5,distance=..0.5]', 'execute if block 1010 202 1012 minecraft:stone' }).results
Assert-Equal $true $results[0].success 'the actor has walked there'
Assert-Equal $true $results[1].success 'the cue was given'
$deadline = (Get-Date).AddSeconds(15)
do { Start-Sleep -Milliseconds 300; $scenes = Invoke-Tool 'get_scenes' } until (-not $scenes.last.playing -or (Get-Date) -gt $deadline)
Assert-Equal $false $scenes.last.playing 'scene over'
Assert-Equal $null $scenes.last.problems 'without problems'
$results = (Invoke-Tool 'run_commands' @{ commands = 'execute if entity @e[tag=scene.actor]', 'execute if block 1010 202 1012 minecraft:air' }).results
Assert-Equal $false $results[0].success 'the actor is gone'
Assert-Equal $true $results[1].success 'and the place put back'
if ($Side -eq 'client')
{
    # avi, because not every computer has ffmpeg.
    $video = (Invoke-Tool 'record_scene' @{ name = 'smoke'; height = 480; fps = 25; format = 'avi' }).video
    $deadline = (Get-Date).AddSeconds(60)
    do { Start-Sleep -Milliseconds 300; $scenes = Invoke-Tool 'get_scenes' } until ($scenes.last.video.status -like 'saved*' -or $scenes.last.video.error -or (Get-Date) -gt $deadline)
    Assert-Equal 'saved' $scenes.last.video.status 'video status'
    Assert-Equal $scenes.last.seconds $scenes.last.video.secondsWritten 'length of the video'
    Assert-Equal $true ((Get-Item $video.file).Length -gt 100000) 'the video has pictures'
    Remove-Item $video.file
}
Assert-Equal 'smoke' (Invoke-Tool 'delete_scene' @{ name = 'smoke' }).deleted 'scene deleted'

# A build, kept as a file, placed again turned, and undone.
$corner = 1010, 210, 990
Invoke-Tool 'place_blocks' @{
    origin = $corner
    shapes = @(
        @{ shape = 'box'; block = 'minecraft:stone'; from = 0, 0, 0; to = 2, 2, 0 }
        @{ shape = 'blocks'; block = 'minecraft:chest[facing=south]{Items:[{Slot:0b,id:"minecraft:diamond",Count:3b,count:3}]}'; positions = @(, @(2, 0, 1)) }
    )
    entities = @(@{ entity = 'minecraft:item_frame'; position = 0, 1, 1; facing = 'south'; item = 'minecraft:clock' })
} | Out-Null
$saved = Invoke-Tool 'save_build' @{ name = 'smoke'; from = $corner; to = 1012, 212, 991; description = 'Smoke'; replace = $true }
Assert-Equal '3x3x2' $saved.size 'size of the build'
Assert-Equal 10 $saved.blocks 'blocks in the build'
Assert-Equal 1 $saved.entityCount 'decorations in the build'
Assert-Equal $true (Invoke-Mcp 'tools/call' @{ name = 'save_build'; arguments = @{ name = 'smoke'; from = $corner; to = 1012, 212, 991 } }).isError 'a build is not overwritten unasked'
Assert-Equal 'Smoke' (Invoke-Tool 'get_builds').builds.Where({ $_.name -eq 'smoke' })[0].description 'the build is listed'
$placed = Invoke-Tool 'place_blocks' @{ shapes = @(@{ shape = 'build'; name = 'smoke'; target = 992, 210, 1004; rotate = 90 }) }
Assert-Equal 10 $placed.blocksChanged 'blocks of the build placed'
Assert-Equal 1 $placed.entitiesPlaced 'decorations of the build placed'
$results = (Invoke-Tool 'run_commands' @{ commands = 'execute if block 992 210 1006 minecraft:chest[facing=west]{Items:[{id:"minecraft:diamond"}]}', 'execute if block 993 212 1004 minecraft:stone', 'execute if entity @e[type=item_frame,x=992,y=211,z=1004,dx=0,dy=0,dz=0]' }).results
Assert-Equal $true $results[0].success 'the chest turned, with its contents'
Assert-Equal $true $results[1].success 'the wall turned'
Assert-Equal $true $results[2].success 'the frame turned'
Assert-Equal 'undone' (Invoke-Tool 'undo_edit').status 'undo of the placed build'
Assert-Equal 'smoke' (Invoke-Tool 'delete_build' @{ name = 'smoke' }).deleted 'build deleted'

# A snapshot takes back what undo cannot: commands, deaths and what came since.
$place = @{ from = 1008, 209, 989; to = 1015, 214, 992 }
Invoke-Tool 'run_commands' @{ commands = @('summon minecraft:cow 1010.5 213 990.5 {NoAI:1b,NoGravity:1b,Tags:["smoke-old"],CustomName:''"Smoke"''}') } | Out-Null
$saved = Invoke-Tool 'save_snapshot' (@{ name = 'smoke'; entities = 'all'; replace = $true } + $place)
Assert-Equal 2 $saved.entityCount 'cow and frame in the snapshot'
Invoke-Tool 'run_commands' @{ commands = 'data remove block 1012 210 991 Items', 'fill 1010 210 990 1011 212 990 minecraft:air', 'kill @e[tag=smoke-old]', 'summon minecraft:pig 1013.5 213 990.5 {NoAI:1b,NoGravity:1b,Tags:["smoke-new"]}' } | Out-Null
$restored = Invoke-Tool 'restore_snapshot' @{ name = 'smoke' }
Assert-Equal 'done' $restored.status 'snapshot restored'
$check = 'execute if block 1012 210 991 minecraft:chest{Items:[{id:"minecraft:diamond"}]}', 'execute if block 1010 212 990 minecraft:stone', 'execute if entity @e[tag=smoke-old,name=Smoke]', 'execute unless entity @e[tag=smoke-new]'
$results = (Invoke-Tool 'run_commands' @{ commands = $check }).results
foreach ($index in 0..3) { Assert-Equal $true $results[$index].success "after restoring: $($check[$index])" }
Assert-Equal 'undone' (Invoke-Tool 'undo_edit').status 'undo of the restoring'
$results = (Invoke-Tool 'run_commands' @{ commands = $check }).results
foreach ($index in 0..3) { Assert-Equal $false $results[$index].success "after undoing it: $($check[$index])" }
Assert-Equal 'smoke' (Invoke-Tool 'delete_snapshot' @{ name = 'smoke' }).deleted 'snapshot deleted'
Invoke-Tool 'run_commands' @{ commands = @('kill @e[tag=smoke-new]') } | Out-Null
Assert-Equal 'undone' (Invoke-Tool 'undo_edit').status 'undo of the build'

$removed = Invoke-Tool 'remove_squads' @{ squads = 'smoke-giants', 'smoke-birds', 'smoke-armed' }
Assert-Equal 3 @($removed.squads.Where({ $_.removed })).Count 'squads removed'
Assert-Equal 'undone' (Invoke-Tool 'undo_edit').status 'undo of the platform'
Invoke-Tool 'run_commands' @{ commands = @('forceload remove 990 990 1015 1015') } | Out-Null
Write-Host 'Passed'
