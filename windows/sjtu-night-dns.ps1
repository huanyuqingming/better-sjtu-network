<#
.SYNOPSIS
    SJTU Night DNS Auto-Switcher (Windows)
    在设定时段（默认 00:00-08:00）自动配置加密 DNS（DoH），其余时段自动恢复原有网络设置。

.EXAMPLE
    .\sjtu-night-dns.ps1 -Action status
    .\sjtu-night-dns.ps1 -Action install
    .\sjtu-night-dns.ps1 -Action sync
    .\sjtu-night-dns.ps1 -Action enable -DryRun
    .\sjtu-night-dns.ps1 -Action restore
    .\sjtu-night-dns.ps1 -Action uninstall
    .\sjtu-night-dns.ps1 -Action test
#>
[CmdletBinding()]
param(
    [ValidateSet('sync', 'enable', 'restore', 'status', 'install', 'uninstall', 'test', 'menu')]
    [string]$Action = 'status',

    [string]$ConfigPath = '',

    [switch]$DryRun
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if ([string]::IsNullOrWhiteSpace($ConfigPath)) {
    $ConfigPath = Join-Path $PSScriptRoot 'config.json'
}

$Script:TaskName = 'SJTU-Night-DNS-Sync'
$Script:StatePath = Join-Path $PSScriptRoot 'state.json'
$Script:LogPath = Join-Path $PSScriptRoot 'sjtu-night-dns.log'
$Script:DohBaseReg = 'HKLM:\SYSTEM\CurrentControlSet\Services\Dnscache\InterfaceSpecificParameters'

function Write-Log {
    param(
        [string]$Message,
        [ValidateSet('INFO', 'WARN', 'ERROR', 'OK')]
        [string]$Level = 'INFO'
    )
    $ts = (Get-Date).ToString('yyyy-MM-dd HH:mm:ss')
    $line = "[$ts] [$Level] $Message"

    switch ($Level) {
        'ERROR' { Write-Host $line -ForegroundColor Red }
        'WARN'  { Write-Host $line -ForegroundColor Yellow }
        'OK'    { Write-Host $line -ForegroundColor Green }
        default { Write-Host $line }
    }

    try {
        Add-Content -Path $Script:LogPath -Value $line -Encoding UTF8
        $lines = @(Get-Content -Path $Script:LogPath -Encoding UTF8 -ErrorAction SilentlyContinue)
        if ($lines.Count -gt 300) {
            $lines | Select-Object -Last 200 | Set-Content -Path $Script:LogPath -Encoding UTF8
        }
    } catch {
        # Ignore logging errors when running without write permission
    }
}

function Test-IsAdmin {
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    $principal = New-Object Security.Principal.WindowsPrincipal($identity)
    return $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
}

function Assert-Admin {
    if (-not (Test-IsAdmin)) {
        throw '此操作需要管理员权限。请右键以管理员身份运行 PowerShell，或双击“管理工具.bat”。'
    }
}

function Get-Config {
    $defaults = [ordered]@{
        startTime        = '00:00'
        endTime          = '08:00'
        ipv4Dns          = @('223.5.5.5', '223.6.6.6')
        ipv6Mode         = 'doh'      # doh | disable | plain | keep
        ipv6Dns          = @('2400:3200::1', '2400:3200:baba::1')
        enableDoh        = $true
        dohTemplate      = 'https://dns.alidns.com/dns-query'
        allowUdpFallback = $false
        adapters         = @()
    }

    if (-not (Test-Path $ConfigPath)) {
        return [PSCustomObject]$defaults
    }

    $raw = Get-Content -Path $ConfigPath -Raw -Encoding UTF8 | ConvertFrom-Json
    foreach ($key in @($defaults.Keys)) {
        $prop = $raw.PSObject.Properties[$key]
        if ($null -ne $prop -and $null -ne $prop.Value) {
            $defaults[$key] = $prop.Value
        }
    }

    if ($defaults.ipv6Mode -notin @('doh', 'disable', 'plain', 'keep')) {
        throw "config.json 中 ipv6Mode 无效: $($defaults.ipv6Mode)。可选值: doh, disable, plain, keep"
    }

    return [PSCustomObject]$defaults
}

function ConvertTo-Minutes {
    param([string]$TimeText)
    if ($TimeText -notmatch '^([01]?\d|2[0-3]):([0-5]\d)$') {
        throw "时间格式无效: '$TimeText'，请使用 HH:mm（例如 00:00、08:00）"
    }
    return ([int]$Matches[1] * 60) + [int]$Matches[2]
}

function Test-InNightWindow {
    param(
        [PSCustomObject]$Config,
        [datetime]$Now = (Get-Date)
    )
    $nowMin = ($Now.Hour * 60) + $Now.Minute
    $startMin = ConvertTo-Minutes $Config.startTime
    $endMin = ConvertTo-Minutes $Config.endTime

    if ($startMin -lt $endMin) {
        return ($nowMin -ge $startMin -and $nowMin -lt $endMin)
    } elseif ($startMin -gt $endMin) {
        return ($nowMin -ge $startMin -or $nowMin -lt $endMin)
    }
    return $false
}

function Test-SupportsNativeDoh {
    return [bool](Get-Command -Name 'Add-DnsClientDohServerAddress' -ErrorAction SilentlyContinue)
}

function Get-PhysicalAdapters {
    return @(Get-NetAdapter -ErrorAction SilentlyContinue | Where-Object {
        $_.HardwareInterface -eq $true -and -not $_.Virtual
    })
}

function Get-TargetAdapters {
    param([PSCustomObject]$Config)

    $configured = @($Config.adapters | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
    if ($configured.Count -gt 0) {
        return @(Get-NetAdapter -ErrorAction SilentlyContinue | Where-Object { $_.Name -in $configured })
    }

    return @(Get-PhysicalAdapters | Where-Object { $_.Status -eq 'Up' })
}

function Get-StaticDnsFromRegistry {
    param(
        [string]$InterfaceGuid,
        [ValidateSet('IPv4', 'IPv6')]
        [string]$Family
    )
    $subKey = if ($Family -eq 'IPv4') { 'Tcpip' } else { 'Tcpip6' }
    $regPath = "HKLM:\SYSTEM\CurrentControlSet\Services\$subKey\Parameters\Interfaces\$InterfaceGuid"
    if (-not (Test-Path $regPath)) {
        return @()
    }
    $item = Get-ItemProperty -Path $regPath -Name 'NameServer' -ErrorAction SilentlyContinue
    if ($null -eq $item -or [string]::IsNullOrWhiteSpace($item.NameServer)) {
        return @()
    }
    return @($item.NameServer -split '[,\s]+' | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
}

function Get-InterfaceDohSnapshot {
    param([string]$InterfaceGuid)

    $result = [ordered]@{
        doh  = [ordered]@{}
        doh6 = [ordered]@{}
    }

    foreach ($bucket in @('Doh', 'Doh6')) {
        $path = Join-Path $Script:DohBaseReg "$InterfaceGuid\DohInterfaceSettings\$bucket"
        if (Test-Path $path) {
            $children = @(Get-ChildItem -Path $path -ErrorAction SilentlyContinue)
            foreach ($child in $children) {
                $props = Get-ItemProperty -Path $child.PSPath -ErrorAction SilentlyContinue
                $entry = [ordered]@{}
                if ($null -ne $props) {
                    if ($null -ne $props.PSObject.Properties['DohFlags']) {
                        $entry['DohFlags'] = [int64]$props.DohFlags
                    }
                    if ($null -ne $props.PSObject.Properties['DohTemplate']) {
                        $entry['DohTemplate'] = [string]$props.DohTemplate
                    }
                }
                $keyName = $bucket.ToLowerInvariant()
                $result[$keyName][$child.PSChildName] = $entry
            }
        }
    }

    return $result
}

function Get-AdapterSnapshot {
    param($Adapter)

    $guid = $Adapter.InterfaceGuid
    $ipv4Static = @(Get-StaticDnsFromRegistry -InterfaceGuid $guid -Family 'IPv4')
    $ipv6Static = @(Get-StaticDnsFromRegistry -InterfaceGuid $guid -Family 'IPv6')
    $v6Binding = Get-NetAdapterBinding -Name $Adapter.Name -ComponentID 'ms_tcpip6' -ErrorAction SilentlyContinue

    return [ordered]@{
        name               = [string]$Adapter.Name
        interfaceGuid      = [string]$guid
        ipv4Mode           = if ($ipv4Static.Count -gt 0) { 'static' } else { 'dhcp' }
        ipv4Servers        = $ipv4Static
        ipv6Mode           = if ($ipv6Static.Count -gt 0) { 'static' } else { 'dhcp' }
        ipv6Servers        = $ipv6Static
        ipv6BindingEnabled = if ($null -ne $v6Binding) { [bool]$v6Binding.Enabled } else { $true }
        dohSettings        = Get-InterfaceDohSnapshot -InterfaceGuid $guid
        savedAt            = (Get-Date).ToString('o')
    }
}

function Load-State {
    if (-not (Test-Path $Script:StatePath)) {
        return $null
    }
    try {
        return (Get-Content -Path $Script:StatePath -Raw -Encoding UTF8 | ConvertFrom-Json)
    } catch {
        Write-Log "读取 state.json 失败: $($_.Exception.Message)" -Level 'WARN'
        return $null
    }
}

function Save-State {
    param($StateObj)
    $json = $StateObj | ConvertTo-Json -Depth 8
    Set-Content -Path $Script:StatePath -Value $json -Encoding UTF8
}

function Ensure-GlobalDohServer {
    param(
        [string]$ServerAddress,
        [string]$DohTemplate,
        [bool]$AllowUdpFallback
    )
    if (-not (Test-SupportsNativeDoh)) {
        return
    }

    $existing = Get-DnsClientDohServerAddress -ServerAddress $ServerAddress -ErrorAction SilentlyContinue
    if ($null -eq $existing) {
        if ($DryRun) {
            Write-Log "[DryRun] 添加系统 DoH 服务器: $ServerAddress -> $DohTemplate"
        } else {
            Add-DnsClientDohServerAddress -ServerAddress $ServerAddress `
                -DohTemplate $DohTemplate `
                -AllowFallbackToUdp $AllowUdpFallback `
                -AutoUpgrade $true | Out-Null
        }
    } else {
        if ($DryRun) {
            Write-Log "[DryRun] 更新系统 DoH 服务器: $ServerAddress -> $DohTemplate (AutoUpgrade=True)"
        } else {
            Set-DnsClientDohServerAddress -ServerAddress $ServerAddress `
                -DohTemplate $DohTemplate `
                -AllowFallbackToUdp $AllowUdpFallback `
                -AutoUpgrade $true | Out-Null
        }
    }
}

function Set-InterfaceDohServers {
    param(
        [string]$InterfaceGuid,
        [ValidateSet('Doh', 'Doh6')]
        [string]$Bucket,
        [string[]]$Servers,
        [string]$DohTemplate,
        [bool]$AllowUdpFallback
    )
    $bucketPath = Join-Path $Script:DohBaseReg "$InterfaceGuid\DohInterfaceSettings\$Bucket"
    $flags = if ($AllowUdpFallback) { [int64]3 } else { [int64]1 }

    if ($DryRun) {
        Write-Log "[DryRun] 写入网卡 $Bucket DoH 配置 ($InterfaceGuid): $($Servers -join ', ') [Flags=$flags]"
        return
    }

    if (-not (Test-Path $bucketPath)) {
        New-Item -Path $bucketPath -Force | Out-Null
    }

    foreach ($ip in $Servers) {
        $ipKey = Join-Path $bucketPath $ip
        if (-not (Test-Path $ipKey)) {
            New-Item -Path $ipKey -Force | Out-Null
        }
        New-ItemProperty -Path $ipKey -Name 'DohFlags' -Value $flags -PropertyType QWord -Force | Out-Null
        New-ItemProperty -Path $ipKey -Name 'DohTemplate' -Value $DohTemplate -PropertyType String -Force | Out-Null
    }
}

function Restore-InterfaceDohServers {
    param(
        [string]$InterfaceGuid,
        $DohSnapshot
    )
    foreach ($bucket in @('Doh', 'Doh6')) {
        $bucketPath = Join-Path $Script:DohBaseReg "$InterfaceGuid\DohInterfaceSettings\$bucket"
        $keyName = $bucket.ToLowerInvariant()

        if ($DryRun) {
            Write-Log "[DryRun] 恢复网卡 $bucket DoH 配置 ($InterfaceGuid)"
            continue
        }

        if (Test-Path $bucketPath) {
            Remove-Item -Path $bucketPath -Recurse -Force -ErrorAction SilentlyContinue
        }

        if ($null -ne $DohSnapshot -and $null -ne $DohSnapshot.PSObject.Properties[$keyName]) {
            $savedBucket = $DohSnapshot.$keyName
            $savedProps = @($savedBucket.PSObject.Properties)
            if ($savedProps.Count -gt 0) {
                New-Item -Path $bucketPath -Force | Out-Null
                foreach ($p in $savedProps) {
                    $ipKey = Join-Path $bucketPath $p.Name
                    New-Item -Path $ipKey -Force | Out-Null
                    $val = $p.Value
                    if ($null -ne $val.PSObject.Properties['DohFlags']) {
                        New-ItemProperty -Path $ipKey -Name 'DohFlags' -Value ([int64]$val.DohFlags) -PropertyType QWord -Force | Out-Null
                    }
                    if ($null -ne $val.PSObject.Properties['DohTemplate']) {
                        New-ItemProperty -Path $ipKey -Name 'DohTemplate' -Value ([string]$val.DohTemplate) -PropertyType String -Force | Out-Null
                    }
                }
            }
        }
    }
}

function Clear-SystemDnsCache {
    if ($DryRun) {
        Write-Log '[DryRun] 刷新系统 DNS 缓存'
        return
    }
    try {
        Clear-DnsClientCache -ErrorAction Stop
    } catch {
        & ipconfig /flushdns | Out-Null
    }
}

function Enable-NightMode {
    param([PSCustomObject]$Config)

    if (-not $DryRun) {
        Assert-Admin
    }

    $targets = @(Get-TargetAdapters -Config $Config)
    if ($targets.Count -eq 0) {
        Write-Log '未找到可用的物理网卡（当前可能未联网），跳过夜间 DNS 应用。' -Level 'WARN'
        return
    }

    $existingState = Load-State
    $adapterMap = [ordered]@{}
    if ($null -ne $existingState -and $null -ne $existingState.PSObject.Properties['adapters']) {
        foreach ($p in $existingState.adapters.PSObject.Properties) {
            $adapterMap[$p.Name] = $p.Value
        }
    }

    $useDoh = [bool]$Config.enableDoh -and (Test-SupportsNativeDoh)
    if ([bool]$Config.enableDoh -and -not (Test-SupportsNativeDoh)) {
        Write-Log '当前 Windows 版本不支持原生 DoH cmdlet，将回退为普通 DNS 设置。' -Level 'WARN'
    }

    $v4List = @($Config.ipv4Dns | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
    $v6List = @($Config.ipv6Dns | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })

    if ($useDoh) {
        foreach ($ip in $v4List) {
            Ensure-GlobalDohServer -ServerAddress $ip -DohTemplate $Config.dohTemplate -AllowUdpFallback ([bool]$Config.allowUdpFallback)
        }
        if ($Config.ipv6Mode -eq 'doh') {
            foreach ($ip in $v6List) {
                Ensure-GlobalDohServer -ServerAddress $ip -DohTemplate $Config.dohTemplate -AllowUdpFallback ([bool]$Config.allowUdpFallback)
            }
        }
    }

    foreach ($adapter in $targets) {
        $guid = [string]$adapter.InterfaceGuid
        if (-not $adapterMap.Contains($guid)) {
            $snapshot = Get-AdapterSnapshot -Adapter $adapter
            $adapterMap[$guid] = $snapshot
            if (-not $DryRun) {
                Save-State ([ordered]@{
                    active    = $true
                    updatedAt = (Get-Date).ToString('o')
                    adapters  = $adapterMap
                })
            }
            Write-Log "已备份网卡 [$($adapter.Name)] 原始 DNS 配置（IPv4=$($snapshot.ipv4Mode), IPv6=$($snapshot.ipv6Mode), IPv6Binding=$($snapshot.ipv6BindingEnabled)）"
        }

        # Apply IPv4 DNS
        if ($v4List.Count -gt 0) {
            if ($DryRun) {
                Write-Log "[DryRun] 设置网卡 [$($adapter.Name)] IPv4 DNS -> $($v4List -join ', ')"
            } else {
                Set-DnsClientServerAddress -InterfaceIndex $adapter.InterfaceIndex -ServerAddresses $v4List
            }
            if ($useDoh) {
                Set-InterfaceDohServers -InterfaceGuid $guid -Bucket 'Doh' -Servers $v4List `
                    -DohTemplate $Config.dohTemplate -AllowUdpFallback ([bool]$Config.allowUdpFallback)
            }
        }

        # Apply IPv6 strategy
        switch ($Config.ipv6Mode) {
            'doh' {
                if ($v6List.Count -gt 0) {
                    if ($DryRun) {
                        Write-Log "[DryRun] 设置网卡 [$($adapter.Name)] IPv6 DNS -> $($v6List -join ', ') (DoH=$useDoh)"
                    } else {
                        Set-DnsClientServerAddress -InterfaceIndex $adapter.InterfaceIndex -ServerAddresses $v6List
                    }
                    if ($useDoh) {
                        Set-InterfaceDohServers -InterfaceGuid $guid -Bucket 'Doh6' -Servers $v6List `
                            -DohTemplate $Config.dohTemplate -AllowUdpFallback ([bool]$Config.allowUdpFallback)
                    }
                }
            }
            'plain' {
                if ($v6List.Count -gt 0) {
                    if ($DryRun) {
                        Write-Log "[DryRun] 设置网卡 [$($adapter.Name)] IPv6 明文 DNS -> $($v6List -join ', ')"
                    } else {
                        Set-DnsClientServerAddress -InterfaceIndex $adapter.InterfaceIndex -ServerAddresses $v6List
                    }
                }
            }
            'disable' {
                if ($DryRun) {
                    Write-Log "[DryRun] 夜间临时禁用网卡 [$($adapter.Name)] IPv6 绑定 (ms_tcpip6)"
                } else {
                    Disable-NetAdapterBinding -Name $adapter.Name -ComponentID 'ms_tcpip6' -ErrorAction SilentlyContinue | Out-Null
                }
            }
            'keep' {
                Write-Log "网卡 [$($adapter.Name)] IPv6 保持不变 (ipv6Mode=keep)"
            }
        }

        Write-Log "网卡 [$($adapter.Name)] 已切换至夜间模式（IPv4=$($v4List -join ','), IPv6Mode=$($Config.ipv6Mode), DoH=$useDoh）" -Level 'OK'
    }

    Clear-SystemDnsCache
    Write-Log '夜间 DNS 配置已生效并刷新 DNS 缓存。' -Level 'OK'
}

function Restore-DayMode {
    if (-not $DryRun) {
        Assert-Admin
    }

    $state = Load-State
    if ($null -eq $state -or -not $state.active) {
        Write-Log '当前未处于夜间模式（无待恢复备份），保持原有网络设置。'
        return
    }

    $allAdapters = @(Get-NetAdapter -ErrorAction SilentlyContinue)
    foreach ($p in $state.adapters.PSObject.Properties) {
        $guid = $p.Name
        $saved = $p.Value
        $adapter = $allAdapters | Where-Object { $_.InterfaceGuid -eq $guid } | Select-Object -First 1
        if ($null -eq $adapter) {
            $adapter = $allAdapters | Where-Object { $_.Name -eq $saved.name } | Select-Object -First 1
        }
        if ($null -eq $adapter) {
            Write-Log "未找到原网卡 [$($saved.name)] ($guid)，跳过恢复。" -Level 'WARN'
            continue
        }

        # Restore IPv6 binding if it was originally enabled
        if ($null -ne $saved.PSObject.Properties['ipv6BindingEnabled']) {
            $v6Binding = Get-NetAdapterBinding -Name $adapter.Name -ComponentID 'ms_tcpip6' -ErrorAction SilentlyContinue
            if ($null -ne $v6Binding -and ([bool]$v6Binding.Enabled -ne [bool]$saved.ipv6BindingEnabled)) {
                if ($DryRun) {
                    Write-Log "[DryRun] 恢复网卡 [$($adapter.Name)] IPv6 绑定 -> $($saved.ipv6BindingEnabled)"
                } elseif ([bool]$saved.ipv6BindingEnabled) {
                    Enable-NetAdapterBinding -Name $adapter.Name -ComponentID 'ms_tcpip6' -ErrorAction SilentlyContinue | Out-Null
                } else {
                    Disable-NetAdapterBinding -Name $adapter.Name -ComponentID 'ms_tcpip6' -ErrorAction SilentlyContinue | Out-Null
                }
            }
        }

        # Reset both IPv4 & IPv6 DNS to DHCP first, then re-apply any originally static DNS
        if ($DryRun) {
            Write-Log "[DryRun] 恢复网卡 [$($adapter.Name)] 原始 DNS (IPv4=$($saved.ipv4Mode), IPv6=$($saved.ipv6Mode))"
        } else {
            Set-DnsClientServerAddress -InterfaceIndex $adapter.InterfaceIndex -ResetServerAddresses
            if ($saved.ipv4Mode -eq 'static' -and @($saved.ipv4Servers).Count -gt 0) {
                Set-DnsClientServerAddress -InterfaceIndex $adapter.InterfaceIndex -ServerAddresses @($saved.ipv4Servers)
            }
            if ($saved.ipv6Mode -eq 'static' -and @($saved.ipv6Servers).Count -gt 0) {
                Set-DnsClientServerAddress -InterfaceIndex $adapter.InterfaceIndex -ServerAddresses @($saved.ipv6Servers)
            }
        }

        Restore-InterfaceDohServers -InterfaceGuid $guid -DohSnapshot $saved.dohSettings
        Write-Log "网卡 [$($adapter.Name)] 已恢复原有网络设置。" -Level 'OK'
    }

    if (-not $DryRun -and (Test-Path $Script:StatePath)) {
        Remove-Item -Path $Script:StatePath -Force -ErrorAction SilentlyContinue
    }

    Clear-SystemDnsCache
    Write-Log '已恢复原有 DNS 配置并刷新 DNS 缓存。' -Level 'OK'
}

function Invoke-Sync {
    param([PSCustomObject]$Config)
    if (Test-InNightWindow -Config $Config) {
        Write-Log "当前处于夜间时段 ($($Config.startTime) - $($Config.endTime))，应用夜间 DNS..."
        Enable-NightMode -Config $Config
    } else {
        Write-Log "当前处于常规时段 ($($Config.startTime) - $($Config.endTime) 之外)，检查并恢复原有设置..."
        Restore-DayMode
    }
}

function Install-ScheduledTask {
    param([PSCustomObject]$Config)
    if (-not $DryRun) {
        Assert-Admin
    }

    # Validate times
    [void](ConvertTo-Minutes $Config.startTime)
    [void](ConvertTo-Minutes $Config.endTime)

    $scriptFile = if (-not [string]::IsNullOrWhiteSpace($PSCommandPath)) {
        $PSCommandPath
    } else {
        Join-Path $PSScriptRoot 'sjtu-night-dns.ps1'
    }

    $argString = "-NoProfile -NonInteractive -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$scriptFile`" -Action sync"
    $taskAction = New-ScheduledTaskAction -Execute 'powershell.exe' -Argument $argString

    $triggers = New-Object System.Collections.ArrayList
    [void]$triggers.Add((New-ScheduledTaskTrigger -Daily -At $Config.startTime))
    [void]$triggers.Add((New-ScheduledTaskTrigger -Daily -At $Config.endTime))
    [void]$triggers.Add((New-ScheduledTaskTrigger -AtStartup))
    [void]$triggers.Add((New-ScheduledTaskTrigger -AtLogOn))

    # Also trigger when network connects (handles Wi-Fi/Ethernet switches during 00:00-08:00)
    try {
        $cimTriggerClass = Get-CimClass -ClassName 'MSFT_TaskEventTrigger' -Namespace 'Root/Microsoft/Windows/TaskScheduler'
        $netTrigger = New-CimInstance -CimClass $cimTriggerClass -ClientOnly
        $netTrigger.Enabled = $true
        $netTrigger.Subscription = "<QueryList><Query Id='0' Path='Microsoft-Windows-NetworkProfile/Operational'><Select Path='Microsoft-Windows-NetworkProfile/Operational'>*[System[Provider[@Name='Microsoft-Windows-NetworkProfile'] and EventID=10000]]</Select></Query></QueryList>"
        $netTrigger.Delay = 'PT3S'
        [void]$triggers.Add($netTrigger)
    } catch {
        Write-Log "附加网络连接事件触发器失败（不影响定时切换）: $($_.Exception.Message)" -Level 'WARN'
    }

    $principal = New-ScheduledTaskPrincipal -UserId 'NT AUTHORITY\SYSTEM' -LogonType ServiceAccount -RunLevel Highest
    $settings = New-ScheduledTaskSettingsSet `
        -AllowStartIfOnBatteries `
        -DontStopIfGoingOnBatteries `
        -StartWhenAvailable `
        -MultipleInstances IgnoreNew `
        -ExecutionTimeLimit (New-TimeSpan -Minutes 2)

    if ($DryRun) {
        Write-Log "[DryRun] 注册计划任务 \$($Script:TaskName) ($($Config.startTime) / $($Config.endTime) / 开机 / 登录 / 联网)"
        return
    }

    $triggerArray = [Microsoft.Management.Infrastructure.CimInstance[]]$triggers.ToArray()

    Register-ScheduledTask -TaskName $Script:TaskName `
        -Action $taskAction `
        -Trigger $triggerArray `
        -Principal $principal `
        -Settings $settings `
        -Description 'SJTU 校园网夜间自动配置 DoH DNS，白天自动恢复原有设置' `
        -Force | Out-Null

    Write-Log "已安装计划任务 [$($Script:TaskName)]：每天 $($Config.startTime) 自动开启、$($Config.endTime) 自动恢复，并支持休眠唤醒与切网自动同步。" -Level 'OK'
    Invoke-Sync -Config $Config
}

function Uninstall-ScheduledTask {
    Assert-Admin
    Restore-DayMode

    $task = Get-ScheduledTask -TaskName $Script:TaskName -ErrorAction SilentlyContinue
    if ($null -ne $task) {
        if ($DryRun) {
            Write-Log "[DryRun] 删除计划任务 [$($Script:TaskName)]"
        } else {
            Unregister-ScheduledTask -TaskName $Script:TaskName -Confirm:$false
            Write-Log "已卸载计划任务 [$($Script:TaskName)]。" -Level 'OK'
        }
    } else {
        Write-Log "计划任务 [$($Script:TaskName)] 尚未安装。"
    }
}

function Show-Status {
    param([PSCustomObject]$Config)

    $now = Get-Date
    $inNight = Test-InNightWindow -Config $Config -Now $now
    $state = Load-State
    $task = Get-ScheduledTask -TaskName $Script:TaskName -ErrorAction SilentlyContinue

    Write-Host ''
    Write-Host '================ SJTU Night DNS 状态 ================' -ForegroundColor Cyan
    Write-Host ("当前时间     : {0} ({1})" -f $now.ToString('yyyy-MM-dd HH:mm:ss'), $(if ($inNight) { '夜间时段' } else { '常规时段' }))
    Write-Host ("自动时段     : {0} - {1}" -f $Config.startTime, $Config.endTime)
    Write-Host ("夜间策略     : IPv4=[{0}] | IPv6Mode={1} | DoH={2} (Win11原生支持={3})" -f ($Config.ipv4Dns -join ', '), $Config.ipv6Mode, $Config.enableDoh, (Test-SupportsNativeDoh))
    Write-Host ("自动定时任务 : {0}" -f $(if ($null -ne $task) { "已安装 (状态: $($task.State))" } else { '未安装' }))
    Write-Host ("夜间模式状态 : {0}" -f $(if ($null -ne $state -and $state.active) { "已激活 (更新于 $($state.updatedAt))" } else { '未激活（保持原有设置）' }))
    Write-Host ''
    Write-Host '--- 物理网卡 DNS 概览 ---' -ForegroundColor Cyan

    $adapters = @(Get-PhysicalAdapters)
    foreach ($a in $adapters) {
        $v4Obj = Get-DnsClientServerAddress -InterfaceIndex $a.InterfaceIndex -AddressFamily IPv4 -ErrorAction SilentlyContinue
        $v6Obj = Get-DnsClientServerAddress -InterfaceIndex $a.InterfaceIndex -AddressFamily IPv6 -ErrorAction SilentlyContinue
        $v6BindObj = Get-NetAdapterBinding -Name $a.Name -ComponentID 'ms_tcpip6' -ErrorAction SilentlyContinue

        $v4 = @(if ($null -ne $v4Obj -and $null -ne $v4Obj.ServerAddresses) { $v4Obj.ServerAddresses })
        $v6 = @(if ($null -ne $v6Obj -and $null -ne $v6Obj.ServerAddresses) { $v6Obj.ServerAddresses })
        $v6Bind = if ($null -ne $v6BindObj) { $v6BindObj.Enabled } else { '(未知)' }

        $v4Str = if ($v4.Count -gt 0) { $v4 -join ', ' } else { '(无)' }
        $v6Str = if ($v6.Count -gt 0) { $v6 -join ', ' } else { '(无)' }
        Write-Host ("[{0}] ({1}) IPv6绑定={2}" -f $a.Name, $a.Status, $v6Bind)
        Write-Host ("    IPv4 DNS: {0}" -f $v4Str)
        Write-Host ("    IPv6 DNS: {0}" -f $v6Str)

        if ($a.Status -eq 'Up' -and $v4) {
            if ($v4 | Where-Object { $_ -match '^(202\.120\.|202\.112\.)' }) {
                Write-Host '    提示: 检测到学校默认 DNS，0:00-8:00 可能会屏蔽部分娱乐站点。' -ForegroundColor Yellow
            } elseif ($v4 | Where-Object { $_ -match '^(192\.168\.|10\.|172\.(1[6-9]|2\d|3[01])\.)' }) {
                Write-Host '    提示: 当前 DNS 指向内网地址（可能经由宿舍路由器）。本工具在本机启用 DoH 仍可直接生效；若想让宿舍所有设备共享，也可同步修改路由器 DNS。' -ForegroundColor DarkGray
            }
        }
    }
    Write-Host '=====================================================' -ForegroundColor Cyan
    Write-Host ''
}

function Invoke-Diagnostics {
    param([string]$Domain = 'www.bilibili.com')
    Write-Host ''
    Write-Host "--- DNS 解析对比检测 ($Domain) ---" -ForegroundColor Cyan
    try {
        $sys = Resolve-DnsName -Name $Domain -Type A -ErrorAction Stop | Where-Object { $_.QueryType -eq 'A' } | Select-Object -ExpandProperty IPAddress
        Write-Host ("系统当前解析 : {0}" -f ($sys -join ', ')) -ForegroundColor Green
    } catch {
        Write-Host ("系统当前解析 : 失败 ({0})" -f $_.Exception.Message) -ForegroundColor Red
    }

    try {
        $dohResp = Invoke-RestMethod -Uri "https://dns.alidns.com/resolve?name=$Domain&type=A" -TimeoutSec 5
        $dohIps = @($dohResp.Answer | Where-Object { $_.type -eq 1 } | Select-Object -ExpandProperty data)
        Write-Host ("阿里 DoH 解析: {0}" -f ($dohIps -join ', ')) -ForegroundColor Green
    } catch {
        Write-Host ("阿里 DoH 解析: 请求失败 ({0})" -f $_.Exception.Message) -ForegroundColor Yellow
    }
    Write-Host ''
}

function Start-InteractiveMenu {
    if (-not (Test-IsAdmin)) {
        Write-Host '正在请求管理员权限...' -ForegroundColor Yellow
        try {
            $scriptPath = $PSCommandPath
            Start-Process -FilePath 'powershell.exe' -Verb RunAs -ArgumentList @(
                '-NoProfile',
                '-ExecutionPolicy', 'Bypass',
                '-File', "`"$scriptPath`"",
                '-Action', 'menu'
            )
        } catch {
            Write-Host "请求管理员权限失败或已取消: $($_.Exception.Message)" -ForegroundColor Red
            [void](Read-Host '按回车键退出')
        }
        return
    }

    try { $Host.UI.RawUI.WindowTitle = 'SJTU Night DNS 管理工具' } catch {}

    while ($true) {
        Clear-Host
        $cfg = Get-Config
        Write-Host '====================================================' -ForegroundColor Cyan
        Write-Host '         SJTU 校园网夜间 DNS 自动切换工具' -ForegroundColor Cyan
        Write-Host ("     (当前配置时段: {0}-{1} 启用 DoH，其余恢复原配置)" -f $cfg.startTime, $cfg.endTime) -ForegroundColor Cyan
        Write-Host '====================================================' -ForegroundColor Cyan
        Write-Host ''
        Write-Host '  [1] 查看当前状态'
        Write-Host '  [2] 安装自动定时任务（推荐：00:00 开启 / 08:00 恢复）'
        Write-Host '  [3] 卸载自动定时任务（并恢复原有网络设置）'
        Write-Host '  [4] 立即手动开启夜间模式（测试用）'
        Write-Host '  [5] 立即手动恢复原有设置'
        Write-Host '  [6] 检测 B 站 DNS 解析对比'
        Write-Host '  [7] 用记事本编辑配置文件 (config.json)'
        Write-Host '  [0] 退出'
        Write-Host ''

        $choice = (Read-Host '请输入选项编号并回车').Trim()
        Write-Host ''

        try {
            switch ($choice) {
                '1' { Show-Status -Config (Get-Config) }
                '2' { Install-ScheduledTask -Config (Get-Config) }
                '3' { Uninstall-ScheduledTask }
                '4' { Enable-NightMode -Config (Get-Config) }
                '5' { Restore-DayMode }
                '6' { Invoke-Diagnostics }
                '7' {
                    Start-Process -FilePath 'notepad.exe' -ArgumentList "`"$ConfigPath`"" -Wait
                    Write-Host '如果修改了时段，请重新执行 [2] 以更新计划任务时间。' -ForegroundColor Yellow
                }
                '0' { return }
                default { Write-Host '无效选项，请输入 0-7 之间的数字。' -ForegroundColor Yellow }
            }
        } catch {
            Write-Log $_.Exception.Message -Level 'ERROR'
        }

        Write-Host ''
        [void](Read-Host '按回车键返回菜单')
    }
}

try {
    $config = Get-Config
    switch ($Action) {
        'menu'      { Start-InteractiveMenu }
        'status'    { Show-Status -Config $config }
        'sync'      { Invoke-Sync -Config $config }
        'enable'    { Enable-NightMode -Config $config }
        'restore'   { Restore-DayMode }
        'install'   { Install-ScheduledTask -Config $config }
        'uninstall' { Uninstall-ScheduledTask }
        'test'      { Invoke-Diagnostics }
    }
} catch {
    Write-Log $_.Exception.Message -Level 'ERROR'
    exit 1
}
