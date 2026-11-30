param(
    [Parameter(Mandatory)]
    [ValidateSet('home_wallpaper', 'preset')]
    [string]$Mode
)

$ErrorActionPreference = 'Stop'
$setting = 'theme_customization_overlay_packages'
$sourceProperty = 'android.theme.customization.color_source'
$seedProperty = 'android.theme.customization.system_palette'
$backup = Join-Path $PSScriptRoot 'original-palette.json'

function Invoke-AndroidShell {
    param([Parameter(Mandatory)][string]$Command)

    $output = & $adb -d shell $Command
    if ($LASTEXITCODE -ne 0) {
        throw 'ADB failed. Connect the phone by USB and allow USB debugging if prompted.'
    }

    return ($output -join [Environment]::NewLine).Trim()
}

try {
    $adbCommand = Get-Command adb.exe -CommandType Application -ErrorAction SilentlyContinue |
        Select-Object -First 1
    $adb = $adbCommand.Source

    if (-not $adb) {
        $adb = @(
            'C:\platform-tools\adb.exe'
            (Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe')
        ) | Where-Object { Test-Path -LiteralPath $_ -PathType Leaf } | Select-Object -First 1
    }

    if (-not $adb) {
        throw 'ADB was not found. Add Android Platform Tools to your Windows PATH.'
    }

    $original = Invoke-AndroidShell "settings --user 0 get secure $setting"
    $theme = if ($original -eq 'null') {
        [PSCustomObject]@{}
    } else {
        ConvertFrom-Json -InputObject $original
    }

    $seed = [string]$theme.$seedProperty
    if ($Mode -eq 'preset' -and $seed -notmatch '^#?(?:[0-9a-f]{6}|[0-9a-f]{8})$') {
        throw 'ColorOS has not saved a palette yet. Apply the wallpaper and wait for its colors before pinning.'
    }

    if ($theme.$sourceProperty -ne $Mode) {
        if (-not (Test-Path -LiteralPath $backup)) {
            Set-Content -LiteralPath $backup -Value $original -Encoding UTF8
        }

        $theme | Add-Member -NotePropertyName $sourceProperty -NotePropertyValue $Mode -Force
        $json = ConvertTo-Json -InputObject $theme -Depth 20 -Compress
        $encoded = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($json))

        $null = Invoke-AndroidShell "printf '%s' '$encoded' | base64 -d | xargs -0 settings --user 0 put secure $setting"
    }

    $saved = ConvertFrom-Json -InputObject (Invoke-AndroidShell "settings --user 0 get secure $setting")
    if ($saved.$sourceProperty -ne $Mode -or ($Mode -eq 'preset' -and $saved.$seedProperty -ne $seed)) {
        throw 'ColorOS did not retain the requested palette setting.'
    }

    if ($Mode -eq 'home_wallpaper') {
        Write-Host 'Automatic colors enabled.'
        Write-Host 'Apply your wallpaper in Wallpaper Engine, then run Pin Current Palette once the colors look right.'
    } else {
        Write-Host "Pinned the current Material You palette (seed $seed)."
    }
} catch {
    [Console]::Error.WriteLine($_.Exception.Message)
    exit 1
}
