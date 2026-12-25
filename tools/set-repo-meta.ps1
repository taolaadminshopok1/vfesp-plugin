$ErrorActionPreference = 'Stop'

$body = @{
    description = 'Zero-GC PacketEvents 2.x Anti-ESP & Anti-Freecam plugin for Paper/Purpur 1.21.11 (Java 21) with VarHandle block snapshots, peek-safe VoxelDDA, combat grace, and adaptive MSPT throttling.'
    homepage    = 'https://github.com/taolaadminshopok1/vfesp-plugin'
    website     = 'https://github.com/taolaadminshopok1/vfesp-plugin'
    has_wiki    = $false
    has_issues  = $true
    has_projects = $false
    has_discussions = $false
} | ConvertTo-Json

& "$PSScriptRoot\github-api.ps1" -Method PATCH -Path "/repos/taolaadminshopok1/vfesp-plugin" -Body $body
