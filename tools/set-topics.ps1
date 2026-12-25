$ErrorActionPreference = 'Stop'

# GitHub accepts up to 20 topics, each lowercase, max 35 characters.
$topics = @(
    'minecraft',
    'paper',
    'purpur',
    'minecraft-plugin',
    'packetevents',
    'java-21',
    'anti-esp',
    'freecam',
    'anticheat',
    'raytracing'
)

$body = @{ names = $topics } | ConvertTo-Json

& "$PSScriptRoot\github-api.ps1" -Method PUT -Path "/repos/taolaadminshopok1/vfesp-plugin/topics" `
    -Body $body -ContentType 'application/json'
