# First install (or no-wipe -Upgrade) of LineageOS for Bigme Hibreak Pro (B/W, EEA or NO_EEA).
# Needs: adb and fastboot (Android platform tools), the bootloader unlocked, and any stock EEA or
# NO_EEA firmware version (slot A or slot B; also works when switching LineageOS flavours). The
# vendor image is flashed too (stock Bigme_HiBreak_EEA_V1.0_20260312, the one the ROM is built on),
# so the phone's own stock version and region don't matter.
#
# Run from PowerShell in this folder:
#   powershell -ExecutionPolicy Bypass -File .\flash.ps1            (clean install, WIPES THE PHONE)
#   powershell -ExecutionPolicy Bypass -File .\flash.ps1 -Upgrade   (no-wipe upgrade + firmware sync)
#
# Stops at the first error and leaves the phone in fastboot; if anything fails, DO NOT REBOOT -
# fix the cable/port and re-run the same command to resume safely.

param(
    [switch]$Upgrade
)

$ErrorActionPreference = "Stop"
Set-Location -LiteralPath $PSScriptRoot

# Stock firmware names its Bigme project in ro.build.versionCode: these are the black-and-white
# HiBreak Pro projects this package installs on (any version). Not CN: never checked.
$SupportedProjects = @("B651 EEA_M1", "B651 EEA_M2", "B651 NO_EEA_M1", "B651 NO_EEA_M2")
# Without a versionCode (LineageOS, which runs our EEA vendor on every phone, or old stock EEA
# firmware) the product in ro.vendor.build.fingerprint (Bigme/<product>/...) must be this one.
$VendorProduct = "HiBreak_EEA"
$script:Flashing = $false

function Write-Step([string]$Message) {
    Write-Host ""
    Write-Host "==> $Message"
}

function Fail([string]$Message) {
    # Caught below (prints ERROR, the resume warning while flashing, and exits 1).
    throw $Message
}

# Windows PowerShell 5.1 turns native stderr into terminating ErrorRecords when
# $ErrorActionPreference = "Stop" and output is redirected (2>&1 / 2>$null).
# Temporarily switch to "Continue" around every native call and rely on $LASTEXITCODE.
function Invoke-Native {
    param([Parameter(Mandatory)][string]$Exe, [string[]]$Arguments)
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        & $Exe @Arguments
        $rc = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prev
    }
    if ($rc -ne 0) {
        throw "Command failed ($rc): $Exe $($Arguments -join ' ')"
    }
}

function Invoke-CaptureStdout {
    param([Parameter(Mandatory)][string]$Exe, [string[]]$Arguments)
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $out = (& $Exe @Arguments 2>$null | Out-String)
        $rc = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prev
    }
    return [pscustomobject]@{ Output = $out.Trim(); ExitCode = $rc }
}

function Invoke-CaptureAll {
    param(
        [Parameter(Mandatory)][string]$Exe,
        [string[]]$Arguments,
        [int]$TimeoutSeconds = 0
    )
    if ($TimeoutSeconds -gt 0) {
        $cmd = Get-Command $Exe -ErrorAction SilentlyContinue
        $fileName = if ($cmd -and $cmd.Source) { $cmd.Source } else { $Exe }
        $psi = New-Object System.Diagnostics.ProcessStartInfo
        $psi.FileName = $fileName
        $psi.Arguments = (($Arguments | ForEach-Object {
            if ($_ -match '[\s"]') { '"' + ($_ -replace '"', '\"') + '"' } else { $_ }
        }) -join ' ')
        $psi.UseShellExecute = $false
        $psi.RedirectStandardOutput = $true
        $psi.RedirectStandardError = $true
        $psi.CreateNoWindow = $true
        $p = New-Object System.Diagnostics.Process
        $p.StartInfo = $psi
        try {
            [void]$p.Start()
            $outTask = $p.StandardOutput.ReadToEndAsync()
            $errTask = $p.StandardError.ReadToEndAsync()
            if (-not $p.WaitForExit($TimeoutSeconds * 1000)) {
                try { $p.Kill() } catch {}
                return [pscustomobject]@{ Lines = @(); ExitCode = 124 }
            }
            $p.WaitForExit()
            $combined = ($outTask.Result + "`n" + $errTask.Result)
            $lines = @($combined -split "`r?`n")
            return [pscustomobject]@{ Lines = $lines; ExitCode = $p.ExitCode }
        } finally {
            $p.Dispose()
        }
    }
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $lines = @(& $Exe @Arguments 2>&1 | ForEach-Object { "$_" })
        $rc = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prev
    }
    return [pscustomobject]@{ Lines = $lines; ExitCode = $rc }
}

function Get-AdbProp([string]$Prop) {
    $res = Invoke-CaptureStdout "adb" @("shell", "getprop", $Prop)
    if ($res.ExitCode -ne 0) {
        Fail "adb shell getprop $Prop failed (exit $($res.ExitCode))."
    }
    return $res.Output
}

function Get-FastbootConnected {
    $res = Invoke-CaptureStdout "fastboot" @("devices")
    return ($res.Output.Length -gt 0)
}

function Get-FastbootVar([string]$Name) {
    $res = Invoke-CaptureAll "fastboot" @("getvar", $Name) -TimeoutSeconds 5
    foreach ($line in $res.Lines) {
        $s = $line.Trim()
        if ($s -match "^$([regex]::Escape($Name)):\s*(.+)$") {
            return $Matches[1].Trim()
        }
    }
    return ""
}

function Get-FastbootUserspace {
    $v = Get-FastbootVar "is-userspace"
    if ($v -ieq "yes") { return "yes" }
    return "no"
}

function Get-FastbootSlot {
    $s = (Get-FastbootVar "current-slot").TrimStart("_")
    if ($s -eq "a" -or $s -eq "b") { return $s }
    return ""
}

function Assert-OneDevice {
    # Exactly one phone, over adb and fastboot together: with two, every command could go to either.
    $adbLines = @((Invoke-CaptureStdout "adb" @("devices")).Output -split "`r?`n" |
        Select-Object -Skip 1 | Where-Object { $_ -match "\s(device|recovery|sideload|unauthorized)$" })
    $fbLines = @((Invoke-CaptureStdout "fastboot" @("devices")).Output -split "`r?`n" |
        Where-Object { $_.Trim().Length -gt 0 })
    $n = $adbLines.Count + $fbLines.Count
    if ($n -gt 1) { Fail "$n phones connected: connect only the one to flash." }
}

function Wait-FastbootMode([string]$WantUserspace) {
    # Neither LK fastboot nor our recovery's fastbootd draws on the e-ink panel.
    Write-Host "Waiting for the phone. Its screen doesn't change in fastboot mode (it keeps the last"
    Write-Host "image, e.g. the Bigme logo): that is normal. Don't restart the phone."
    for ($i = 0; $i -lt 60; $i++) {
        if (Get-FastbootConnected) {
            if ((Get-FastbootUserspace) -eq $WantUserspace) {
                # "no" is also what a failed getvar gives (fastbootd going down on its way to the
                # bootloader): the bootloader is there once it answers for its slot too.
                if ($WantUserspace -eq "yes" -or (Get-FastbootSlot) -ne "") {
                    return
                }
            }
        }
        Start-Sleep -Seconds 1
    }
    if ($WantUserspace -eq "yes") {
        throw "Timed out waiting for fastbootd (userspace fastboot)."
    } else {
        throw "Timed out waiting for the bootloader (LK fastboot)."
    }
}

$exitCode = 0
try {
    if (-not (Get-Command adb -ErrorAction SilentlyContinue)) {
        Fail "adb not found: install official Google Android platform tools and add them to PATH."
    }
    $fbCmd = Get-Command fastboot -ErrorAction SilentlyContinue
    if (-not $fbCmd) {
        Fail "fastboot not found: install official Google Android platform tools and add them to PATH."
    }
    $fbDir = Split-Path -Parent $fbCmd.Source
    $hasMke2fs = (Get-Command mke2fs -ErrorAction SilentlyContinue) -or
                 (Test-Path -LiteralPath (Join-Path $fbDir "mke2fs.exe")) -or
                 (Test-Path -LiteralPath (Join-Path $fbDir "mke2fs"))
    if (-not $hasMke2fs) {
        Fail "mke2fs not found next to fastboot or on PATH: install official Google Android platform tools (needed for fastboot -w / format:ext4 metadata)."
    }
    $fbVer = Invoke-CaptureAll "fastboot" @("--version") -TimeoutSeconds 5
    if ($fbVer.ExitCode -ne 0) {
        Fail "fastboot --version failed: check your Android platform tools installation."
    }

    Write-Step "Checking the images"
    if (-not (Test-Path -LiteralPath "SHA256SUMS")) {
        Fail "SHA256SUMS not found in $PSScriptRoot"
    }
    $checked = 0
    foreach ($line in Get-Content -LiteralPath "SHA256SUMS") {
        $trimmed = $line.Trim()
        if ($trimmed.Length -eq 0) { continue }
        $checked++
        if ($trimmed -notmatch "^([0-9a-fA-F]{64})\s+\*?(.+)$") {
            Fail "Malformed line in SHA256SUMS: $trimmed"
        }
        $expected = $Matches[1].ToLowerInvariant()
        $file = $Matches[2].Trim()
        if (-not (Test-Path -LiteralPath $file)) {
            Fail "Missing image file: $file"
        }
        $actual = (Get-FileHash -Algorithm SHA256 -LiteralPath $file).Hash.ToLowerInvariant()
        if ($actual -ne $expected) {
            Fail "Checksum mismatch for $file (expected $expected, got $actual)"
        }
        Write-Host "${file}: OK"
    }
    if ($checked -eq 0) {
        Fail "SHA256SUMS lists no images."
    }
    if (-not (Test-Path -LiteralPath "FLAVOR")) {
        Fail "FLAVOR file not found in $PSScriptRoot"
    }
    $pkgFlavor = (Get-Content -LiteralPath "FLAVOR" -Raw).Trim()
    if (@("vanilla", "microg", "gapps") -notcontains $pkgFlavor) {
        Fail "Unexpected package FLAVOR '$pkgFlavor'."
    }

    Write-Step "Detecting the phone"
    Assert-OneDevice
    $mode = ""
    $adbState = Invoke-CaptureStdout "adb" @("get-state")
    if ($adbState.ExitCode -eq 0 -and $adbState.Output -eq "device") {
        $mode = "adb"
    } elseif (Get-FastbootConnected) {
        if ((Get-FastbootUserspace) -eq "yes") {
            $mode = "fastbootd"
        } else {
            $mode = "bootloader"
        }
    } else {
        Fail "No phone found over adb or fastboot: connect it with a good cable (rear USB port recommended), enable USB debugging, and accept the prompt."
    }

    $slot = ""
    if ($mode -eq "adb") {
        $hw = Get-AdbProp "ro.boot.hardware"
        if ($hw -ne "mt6877") {
            Fail "Unexpected hardware '$hw', expected 'mt6877' (Bigme HiBreak Pro)."
        }

        # The serial starts with the model code: B651 is the black-and-white HiBreak Pro.
        $serial = Get-AdbProp "ro.serialno"
        if (-not $serial.StartsWith("B651")) {
            Fail "Unexpected serial '$serial': this ROM is for the black-and-white HiBreak Pro (B651), not the Color or other models."
        }

        # Stock firmware names its project and region (EEA / NO_EEA) in ro.build.versionCode.
        $vcode = Get-AdbProp "ro.build.versionCode"
        $vfp = Get-AdbProp "ro.vendor.build.fingerprint"
        $parts = $vfp.Split("/")
        $product = if ($parts.Length -ge 2) { $parts[1] } else { "" }
        $supportedText = "this ROM supports the black-and-white HiBreak Pro with EEA or NO_EEA firmware ($($SupportedProjects -join ', ')), any version"
        if ($vcode -ne "") {
            if ($SupportedProjects -cnotcontains $vcode) {
                Fail "Unexpected firmware '$vcode' ($vfp): $supportedText."
            }
            $region = $vcode
        } else {
            if ($product -cne $VendorProduct) {
                Fail "Unexpected firmware '$vfp': $supportedText."
            }
            $region = $product
        }
        $build = Get-AdbProp "ro.build.display.id"

        $locked = Get-AdbProp "ro.boot.flash.locked"
        $vstate = Get-AdbProp "ro.boot.vbmeta.device_state"
        if ($locked -ne "0" -and $vstate -ne "unlocked") {
            Fail "Bootloader is locked (ro.boot.flash.locked='$locked', device_state='$vstate'). Unlock it first: adb reboot bootloader && fastboot flashing unlock"
        }

        $rawSlot = Get-AdbProp "ro.boot.slot_suffix"
        $slot = $rawSlot.TrimStart("_")
        if ($slot -ne "a" -and $slot -ne "b") {
            Fail "Unexpected active slot '$rawSlot'."
        }
        if ($Upgrade) {
            $runningFlavor = Get-AdbProp "ro.hibreak.flavor"
            if ($runningFlavor -eq "") {
                Fail "-Upgrade is only for phones already running LineageOS (ro.hibreak.flavor is unset); run without -Upgrade for a clean install."
            }
            if ($runningFlavor -ne $pkgFlavor) {
                Fail "-Upgrade cannot switch flavours (phone is '$runningFlavor', package is '$pkgFlavor'). Switching flavours without wiping corrupts app data; run without -Upgrade for a clean install."
            }
            Write-Host "phone ready over adb: Bigme HiBreak Pro $region ($build, flavour $runningFlavor), unlocked, slot $slot"
        } else {
            Write-Host "phone ready over adb: Bigme HiBreak Pro $region ($build), unlocked, slot $slot"
        }
    } else {
        # Verify model serial even when started/resumed from fastboot (prevents flashing wrong model).
        $serial = Get-FastbootVar "serialno"
        if ($serial -eq "") {
            $fbDev = (Invoke-CaptureStdout "fastboot" @("devices")).Output -split "`r?`n" |
                Where-Object { $_.Trim().Length -gt 0 } | Select-Object -First 1
            if ($fbDev) { $serial = ($fbDev.Trim() -split '\s+')[0] }
        }
        if (-not $serial.StartsWith("B651")) {
            Fail "Unexpected serial '$serial': this ROM is for the black-and-white HiBreak Pro (B651), not the Color or other models."
        }

        # If started directly in fastbootd (e.g. stock fastbootd), reboot to bootloader first so
        # unlocked state is verified and LineageOS recovery (boot_<slot>) is always flashed.
        if ($mode -eq "fastbootd") {
            Write-Step "Rebooting from fastbootd to the bootloader to verify unlock state"
            Invoke-Native fastboot @("reboot", "bootloader")
            Start-Sleep -Seconds 2
            Wait-FastbootMode "no"
            $mode = "bootloader"
        }

        $slot = Get-FastbootSlot
        if ($slot -eq "") {
            Fail "Could not read current-slot from fastboot."
        }
        $unlocked = Get-FastbootVar "unlocked"
        if ($unlocked -ine "yes") {
            Fail "Bootloader reports unlocked='$unlocked' (must be unlocked before flashing)."
        }
        Write-Host "phone detected in $mode mode (serial $serial), unlocked, slot $slot"
        Write-Host ""
        Write-Host "WARNING: The firmware region cannot be verified in fastboot mode. Only continue if this" -ForegroundColor Yellow
        Write-Host "is a black-and-white HiBreak Pro (B651) with EEA or NO_EEA firmware, NOT a CN phone." -ForegroundColor Yellow
        if ($Upgrade) {
            Write-Host "WARNING: Installed flavour cannot be verified in fastboot mode; only continue if the phone already runs $pkgFlavor." -ForegroundColor Yellow
        }
        $regionAnswer = Read-Host "Type EEA or NO_EEA to confirm which HiBreak Pro this is"
        if ($regionAnswer -cne "EEA" -and $regionAnswer -cne "NO_EEA") {
            Fail "Cancelled."
        }
    }

    Write-Host ""
    Write-Host "Tip: use a known-good USB cable connected directly to a rear port on your computer."
    if ($Upgrade) {
        $otherSlot = if ($slot -eq "a") { "b" } else { "a" }
        Write-Host "This UPGRADES LineageOS ($pkgFlavor) on slot $slot and syncs firmware to slot $otherSlot WITHOUT wiping your data."
        $answer = Read-Host "Type UPGRADE to continue"
        if ($answer -cne "UPGRADE") {
            Fail "Cancelled."
        }
    } else {
        Write-Host "This ERASES everything on the phone and installs LineageOS ($pkgFlavor) onto slot $slot."
        $answer = Read-Host "Type YES to continue"
        if ($answer -cne "YES") {
            Fail "Cancelled."
        }
    }

    $script:Flashing = $true

    if ($mode -eq "adb") {
        Write-Step "Rebooting to the bootloader"
        Invoke-Native adb @("reboot", "bootloader")
        Start-Sleep -Seconds 2
        Wait-FastbootMode "no"
        $mode = "bootloader"
    }

    if ($mode -eq "bootloader") {
        $slot = Get-FastbootSlot
        if ($slot -eq "") { throw "Could not read current-slot in bootloader." }
        $unlocked = Get-FastbootVar "unlocked"
        if ($unlocked -ine "yes") { throw "Bootloader reports unlocked='$unlocked'." }

        Write-Step "Flashing LineageOS recovery (boot_$slot) and entering fastbootd"
        Invoke-Native fastboot @("flash", "boot_$slot", "boot.img")
        Invoke-Native fastboot @("reboot", "fastboot")
        Start-Sleep -Seconds 2
        Wait-FastbootMode "yes"
        $mode = "fastbootd"
    }

    if ($mode -eq "fastbootd") {
        $slot = Get-FastbootSlot
        if ($slot -eq "") { throw "Could not read current-slot in fastbootd." }

        $snap = Get-FastbootVar "snapshot-update-status"
        if ($snap -ne "" -and $snap -ne "none") {
            if ($Upgrade) {
                throw "A previous OTA update is still finishing ($snap): reboot into Android, wait ~2 minutes for it to finish, then re-run flash.ps1 -Upgrade."
            }
            Write-Step "Cancelling pending Virtual A/B snapshot ($snap)"
            Invoke-Native fastboot @("snapshot-update", "cancel")
        }

        Write-Step "Syncing firmware to inactive slot"
        Invoke-Native fastboot @("oem", "sync-firmware")

        Write-Step "Flashing system, system_ext, product, vendor (slot $slot)"
        Invoke-Native fastboot @("flash", "system_$slot", "system.img")
        Invoke-Native fastboot @("flash", "system_ext_$slot", "system_ext.img")
        Invoke-Native fastboot @("flash", "product_$slot", "product.img")
        Invoke-Native fastboot @("flash", "vendor_$slot", "vendor.img")

        Write-Step "Rebooting to the bootloader"
        Invoke-Native fastboot @("reboot", "bootloader")
        Start-Sleep -Seconds 2
        Wait-FastbootMode "no"
    }

    $slot = Get-FastbootSlot
    if ($slot -eq "") { throw "Could not read current-slot in bootloader." }

    Write-Step "Flashing boot, dtbo, vbmeta (slot $slot)"
    Invoke-Native fastboot @("flash", "boot_$slot", "boot.img")
    Invoke-Native fastboot @("flash", "dtbo_$slot", "dtbo.img")
    Invoke-Native fastboot @("flash", "vbmeta_$slot", "vbmeta.img")
    Invoke-Native fastboot @("flash", "vbmeta_system_$slot", "vbmeta_system.img")
    Invoke-Native fastboot @("flash", "vbmeta_vendor_$slot", "vbmeta_vendor.img")

    if ($Upgrade) {
        Write-Step "Keeping user data and metadata (-Upgrade)"
    } else {
        Write-Step "Wiping data and metadata"
        Invoke-Native fastboot @("-w")
        Invoke-Native fastboot @("format:ext4", "metadata")
    }

    $script:Flashing = $false
    Write-Step "Rebooting into LineageOS (the first boot takes a few minutes)"
    Invoke-Native fastboot @("reboot")
} catch {
    Write-Host ""
    Write-Host "ERROR: $_" -ForegroundColor Red
    $exitCode = 1
} finally {
    if ($script:Flashing) {
        Write-Host ""
        Write-Host "========================================================================" -ForegroundColor Yellow
        Write-Host "FLASHING STOPPED PARTWAY THROUGH - DO NOT REBOOT THE PHONE!" -ForegroundColor Yellow
        Write-Host "Rebooting with half-flashed partitions can trigger a dm-verity bootloop." -ForegroundColor Yellow
        $resume = if ($Upgrade) { ".\flash.ps1 -Upgrade" } else { ".\flash.ps1" }
        Write-Host "Leave the phone in fastboot mode (the screen keeps showing the last" -ForegroundColor Yellow
        Write-Host "image, that is normal), check/swap your USB cable (use a rear port" -ForegroundColor Yellow
        Write-Host "directly on the computer, not a hub), and re-run $resume to" -ForegroundColor Yellow
        Write-Host "resume safely." -ForegroundColor Yellow
        Write-Host "========================================================================" -ForegroundColor Yellow
    }
}
if ($exitCode -ne 0) { exit $exitCode }
