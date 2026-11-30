param(
    [Parameter(Mandatory)]
    [ValidateSet('home_wallpaper', 'preset', 'custom')]
    [string]$Mode
)

$ErrorActionPreference = 'Stop'
$setting = 'theme_customization_overlay_packages'
$sourceProperty = 'android.theme.customization.color_source'
$seedProperty = 'android.theme.customization.system_palette'
$backup = Join-Path $PSScriptRoot 'original-palette.json'

$customName = 'AndroidMaterialYouCustom'
$customOverlay = "com.android.shell:$customName"

function Invoke-AndroidShell {
    param(
        [Parameter(Mandatory)][string]$Command,
        [string]$Operation = 'Android command'
    )

    $ErrorActionPreference = 'Continue'
    $output = & $adb -d shell $Command 2>&1
    $code = $LASTEXITCODE
    $message = ($output -join [Environment]::NewLine).Trim()

    if ($code -ne 0) {
        if ($message) {
            throw "$Operation failed (exit code $code). $message"
        }
        throw "$Operation failed (exit code $code). Android returned no diagnostic."
    }

    return $message
}

function Write-AndroidTheme {
    param([Parameter(Mandatory)][string]$Json)

    if ($Json -eq 'null') {
        $null = Invoke-AndroidShell "settings --user 0 delete secure $setting" -Operation 'Restoring the Android theme preference'
        return
    }

    $encoded = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($Json))
    $null = Invoke-AndroidShell "printf '%s' '$encoded' | base64 -d | xargs -0 settings --user 0 put secure $setting" -Operation 'Saving the Android theme preference'
}

function Get-CustomPalette {
    $path = Join-Path $PSScriptRoot 'palette.css'
    $css = [regex]::Replace((Get-Content -Raw -LiteralPath $path), '/\*[\s\S]*?\*/', '')
    $block = [regex]::Match($css, '^\s*:root\s*\{([^{}]*)\}\s*$')
    if (-not $block.Success) {
        throw 'palette.css must contain a single :root block.'
    }

    $values = [ordered]@{}
    foreach ($declaration in ($block.Groups[1].Value -split ';')) {
        if (-not $declaration.Trim()) {
            continue
        }

        $item = [regex]::Match($declaration, '^\s*--(system-[a-z0-9-]+)\s*:\s*(\S+)\s*$')
        if (-not $item.Success) {
            throw "Invalid palette declaration: $($declaration.Trim())"
        }

        $name = $item.Groups[1].Value
        if ($values.Contains($name)) {
            throw "Duplicate color: --$name"
        }
        $values[$name] = $item.Groups[2].Value
    }

    if ($values.Count -eq 0) {
        throw 'No colors were found in palette.css.'
    }

    $colors = [ordered]@{}
    foreach ($name in $values.Keys) {
        $value = $values[$name]
        if ($value -match '^var\(--(system-[a-z0-9-]+)\)$') {
            $value = $values[$Matches[1]]
        }
        if ($value -notmatch '^#(?:[0-9a-f]{3}|[0-9a-f]{4}|[0-9a-f]{6}|[0-9a-f]{8})$') {
            throw "--$name must be a CSS hex color or refer directly to another hex color."
        }

        $hex = $value.Substring(1)
        if ($hex.Length -le 4) {
            $hex = $hex -replace '(.)', '$1$1'
        }

        $argb = if ($hex.Length -eq 8) {
            $hex.Substring(6) + $hex.Substring(0, 6)
        } else {
            'FF' + $hex
        }
        $colors[$name.Replace('-', '_')] = $argb.ToUpperInvariant()
    }
    return $colors
}

function Disable-CustomPalette {
    $overlays = Invoke-AndroidShell 'cmd overlay list --user 0 android'
    if ($overlays -match ('(?m)^\s*\[x\]\s+' + [regex]::Escape($customOverlay) + '\s*$')) {
        $null = Invoke-AndroidShell "cmd overlay disable --user 0 $customOverlay"
    }
}

function Set-CustomPalette {
    $colors = Get-CustomPalette
    if ((Invoke-AndroidShell "su -c 'id -u'" -Operation "Checking Magisk root") -ne '0') {
        throw 'Applying a custom palette requires Magisk root for the ADB shell.'
    }

    $xml = [System.Collections.Generic.List[string]]::new()
    $xml.Add('<overlay>')
    foreach ($name in $colors.Keys) {
        $xml.Add(('  <item target="color/{0}" value="0x{1}"/>' -f $name, $colors[$name]))

        # Match framework resources that have a separate night value
        $xml.Add(('  <item target="color/{0}" value="0x{1}" config="night"/>' -f $name, $colors[$name]))
    }
    $xml.Add('</overlay>')

    $fileName = 'android-material-you-' + [guid]::NewGuid().ToString('N') + '.xml'
    $local = Join-Path ([IO.Path]::GetTempPath()) $fileName
    $remote = "/data/local/tmp/$fileName"
    $systemFile = "/data/system/$fileName"
    $registered = $false
    $themeChanged = $false
    $originalTheme = $null
    try {
        [IO.File]::WriteAllLines($local, $xml)
        $null = & $adb -d push $local $remote
        if ($LASTEXITCODE -ne 0) {
            throw 'ADB could not copy the temporary overlay file.'
        }

        # ColorOS reads overlay XML as system_server, which cannot open shell-owned temp files
        $copyForSystem = "umask 077; cp $remote $systemFile && chown system:system $systemFile && chmod 600 $systemFile"
        $null = Invoke-AndroidShell "su -c '$copyForSystem'" -Operation 'Preparing XML for the overlay service'
        $null = Invoke-AndroidShell "su -c 'cmd overlay fabricate --target android --name $customName --file $systemFile'" -Operation 'Registering the custom overlay'
        $registered = $true

        # Keep ColorOS and apps on the CSS accent if the framework overlay is reset
        $seed = $colors['system_accent1_500']
        if ($seed) {
            $originalTheme = Invoke-AndroidShell "settings --user 0 get secure $setting" -Operation 'Reading the Android theme preference'
            $theme = if ($originalTheme -eq 'null') {
                [PSCustomObject]@{}
            } else {
                ConvertFrom-Json -InputObject $originalTheme
            }

            if ($theme.$sourceProperty -ne 'preset' -or
                $theme.$seedProperty -ne $seed -or
                $theme.'android.theme.customization.accent_color' -ne $seed -or
                $theme.material_you_overlay_enable -ne 1) {
                if (-not (Test-Path -LiteralPath $backup)) {
                    Set-Content -LiteralPath $backup -Value $originalTheme -Encoding UTF8
                }
                $theme | Add-Member -NotePropertyName $sourceProperty -NotePropertyValue 'preset' -Force
                $theme | Add-Member -NotePropertyName $seedProperty -NotePropertyValue $seed -Force
                $theme | Add-Member -NotePropertyName 'android.theme.customization.accent_color' -NotePropertyValue $seed -Force
                $theme | Add-Member -NotePropertyName 'material_you_overlay_enable' -NotePropertyValue 1 -Force
                $themeChanged = $true
                Write-AndroidTheme (ConvertTo-Json -InputObject $theme -Depth 20 -Compress)
                Start-Sleep -Milliseconds 1250
            }

            $saved = ConvertFrom-Json -InputObject (Invoke-AndroidShell "settings --user 0 get secure $setting")
            if ($saved.$sourceProperty -ne 'preset' -or $saved.$seedProperty -ne $seed) {
                throw 'ColorOS did not retain the custom palette seed.'
            }
        }

        $null = Invoke-AndroidShell "su -c 'cmd overlay enable --user 0 $customOverlay'" -Operation 'Enabling the custom overlay'
        Start-Sleep -Milliseconds 750

        $probe = 'for name in ' + ($colors.Keys -join ' ') +
            '; do value=$(cmd overlay lookup --user 0 android android:color/$name 2>/dev/null); printf "%s %s\n" "$name" "$value"; done'
        $resolved = @{}
        # Encode the script so Windows PowerShell preserves the Android shell quotes
        $encodedProbe = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($probe))
        $lookups = Invoke-AndroidShell "printf '%s' '$encodedProbe' | base64 -d | sh" -Operation 'Verifying Android colors'
        foreach ($line in ($lookups -split '\r?\n')) {
            if ($line -match '^(system_[a-z0-9_]+)\s+.*#([0-9a-f]{8}|[0-9a-f]{6})\s*$') {
                $name = $Matches[1]
                $value = $Matches[2]
                if ($value.Length -eq 6) {
                    $value = 'FF' + $value
                }
                $resolved[$name] = $value
            }
        }

        $failed = @($colors.Keys | Where-Object { $resolved[$_] -ne $colors[$_] })
        if ($failed.Count -gt 0) {
            $examples = ($failed | Select-Object -First 4) -join ', '
            throw "Android did not apply $($failed.Count) custom colors in the current theme: $examples"
        }

        Write-Host "Custom palette applied. Verified $($colors.Count) colors in the current theme."
    } catch {
        if ($registered) {
            try {
                Disable-CustomPalette
            } catch {
                Write-Warning 'The custom overlay could not be disabled automatically. Run Enable Automatic Colors to retry.'
            }
        }
        if ($themeChanged) {
            try {
                Write-AndroidTheme $originalTheme
            } catch {
                Write-Warning $_.Exception.Message
            }
        }
        throw
    } finally {
        Remove-Item -LiteralPath $local -ErrorAction SilentlyContinue
        try {
            $null = Invoke-AndroidShell "rm -f '$remote'; su -c 'rm -f $systemFile'" -Operation 'Removing temporary XML files'
        } catch {
            Write-Warning $_.Exception.Message
        }
    }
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

    if ($Mode -eq 'custom') {
        Set-CustomPalette
        exit 0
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
        Write-AndroidTheme (ConvertTo-Json -InputObject $theme -Depth 20 -Compress)
    }

    $saved = ConvertFrom-Json -InputObject (Invoke-AndroidShell "settings --user 0 get secure $setting")
    if ($saved.$sourceProperty -ne $Mode -or ($Mode -eq 'preset' -and $saved.$seedProperty -ne $seed)) {
        throw 'ColorOS did not retain the requested palette setting.'
    }

    Disable-CustomPalette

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
