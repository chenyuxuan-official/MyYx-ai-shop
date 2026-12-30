[CmdletBinding()]
param(
    [ValidateSet('PrePush', 'Staged', 'Head', 'AllHistory', 'Range')]
    [string]$Target = 'PrePush',
    [string]$Range = '',
    [ValidateRange(50, 30000)]
    [int]$StdinTimeoutMs = 1000,
    [switch]$Audit,
    [switch]$StrictPublic,
    [switch]$SelfTest
)

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

$RepoRoot = Split-Path -Parent $PSScriptRoot
$AllowlistPath = Join-Path $RepoRoot '.public-scan-allowlist'

function Mask-Text([string]$Value, [int]$Keep = 3) {
    if ([string]::IsNullOrEmpty($Value)) { return '' }
    if ($Value.Length -le ($Keep * 2)) {
        return ('*' * $Value.Length)
    }
    return $Value.Substring(0, $Keep) + '***' + $Value.Substring($Value.Length - $Keep) + "(len=$($Value.Length))"
}

function Mask-Email([string]$Email) {
    if ([string]::IsNullOrEmpty($Email) -or (-not $Email.Contains('@'))) {
        return (Mask-Text $Email 2)
    }
    $parts = $Email.Split('@', 2)
    $domain = $parts[1].ToLowerInvariant()
    $safeDomains = @('users.noreply.github.com', 'example.com', 'example.org', 'example.net', 'localhost', 'mayouye.cn', 'test.com')
    if ($safeDomains -contains $domain) {
        return $Email
    }
    return (Mask-Text $parts[0] 2) + '@' + $parts[1]
}

function Invoke-Git {
    param([string[]]$GitArgs)
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = 'git'
    $allArgs = @('-c', 'core.quotepath=false') + $GitArgs
    $escaped = foreach ($a in $allArgs) {
        if ($a -match '[\s"]') { '"' + ($a -replace '"', '\"') + '"' } else { $a }
    }
    $psi.Arguments = ($escaped -join ' ')
    $psi.WorkingDirectory = $RepoRoot
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.UseShellExecute = $false
    $psi.StandardOutputEncoding = [System.Text.Encoding]::UTF8
    $psi.StandardErrorEncoding = [System.Text.Encoding]::UTF8

    $proc = [System.Diagnostics.Process]::Start($psi)
    $stdout = $proc.StandardOutput.ReadToEnd()
    $stderr = $proc.StandardError.ReadToEnd()
    $proc.WaitForExit()
    return [PSCustomObject]@{
        ExitCode = $proc.ExitCode
        StdOut   = $stdout
        StdErr   = $stderr
    }
}

function Load-Allowlist([string]$FilePath) {
    $rules = New-Object System.Collections.Generic.List[object]
    if (-not (Test-Path -LiteralPath $FilePath -PathType Leaf)) {
        return $rules
    }
    $lines = [System.IO.File]::ReadAllLines($FilePath, [System.Text.Encoding]::UTF8)
    foreach ($raw in $lines) {
        $line = $raw.Trim()
        if ([string]::IsNullOrEmpty($line) -or $line.StartsWith('#')) { continue }
        $idx = $line.IndexOf('||')
        if ($idx -lt 0) { continue }
        $pathRx = $line.Substring(0, $idx).Trim()
        $textRx = $line.Substring($idx + 2).Trim()
        if ($pathRx -and $textRx) {
            $rules.Add([PSCustomObject]@{ PathRegex = $pathRx; LineRegex = $textRx })
        }
    }
    return $rules
}

function Test-Allowlisted([string]$FilePath, [string]$LineText, $AllowlistRules) {
    $norm = $FilePath -replace '\\', '/'
    foreach ($r in $AllowlistRules) {
        if (($norm -match $r.PathRegex) -and ($LineText -match $r.LineRegex)) {
            return $true
        }
    }
    return $false
}

$NoReplyEmailRegex = '^(\d+\+)?[A-Za-z0-9-]+@users\.noreply\.github\.com$'
$SafeEmailDomains = @('users.noreply.github.com', 'example.com', 'example.org', 'example.net', 'localhost', 'mayouye.cn', 'test.com')

$ForbiddenFileRules = @(
    @{ Name = 'P0-ENV-FILE'; Regex = '(^|/)\.env($|\.(?!example$))'; Level = 'BLOCK'; Reason = '禁止提交本地环境变量文件' },
    @{ Name = 'P0-SECRETS-LOCAL'; Regex = '(^|/)secrets\.local'; Level = 'BLOCK'; Reason = '禁止提交本地密钥文件' },
    @{ Name = 'P0-PRIVATE-KEY-FILE'; Regex = '\.(pem|key|p12|pfx|jks|keystore)$'; Level = 'BLOCK'; Reason = '禁止提交私钥或证书文件' },
    @{ Name = 'P0-SSH-KEY-FILE'; Regex = '(^|/)id_(rsa|ed25519|ecdsa)(\.pub)?$'; Level = 'BLOCK'; Reason = '禁止提交 SSH 密钥文件' },
    @{ Name = 'P0-PRIVATE-DOCS'; Regex = '(^|/)docs/private(/|$)'; Level = 'BLOCK'; Reason = '禁止提交私有文档目录 docs/private/' }
)

$P2BoundaryFileRules = @(
    @{ Name = 'P2-UPSTREAM-OR-VENDOR-DOC'; Regex = '^docs/references/'; Reason = '包含第三方或上游原始对接文档，公开仓推送前应剥离' },
    @{ Name = 'P2-INTERNAL-CONTEXT'; Regex = '^docs/PROJECT-CONTEXT\.md$'; Reason = '包含内部角色状态表与运维信息，公开仓推送前应剥离' },
    @{ Name = 'P2-INTERNAL-ARCHIVE'; Regex = '^docs/(archive|handoffs)/'; Reason = '包含内部评审分歧或交接记录，公开仓推送前应剥离' },
    @{ Name = 'P2-INTERNAL-AGENT'; Regex = '(^|/)(AGENTS\.md|\.agents/)'; Reason = '包含内部多 Agent 治理配置，公开仓推送前应剥离' }
)

$ContentRules = @(
    @{ Name = 'P0-RESEND-KEY'; Level = 'BLOCK'; Regex = '\bre_[A-Za-z0-9_]{16,}\b'; Lockfile = $true; MaskType = 'secret'; Desc = '疑似 Resend API Key' },
    @{ Name = 'P0-GITHUB-TOKEN'; Level = 'BLOCK'; Regex = '\b(?:ghp|gho|ghu|ghs|ghr|github_pat)_[A-Za-z0-9_]{16,}\b'; Lockfile = $true; MaskType = 'secret'; Desc = '疑似 GitHub Token' },
    @{ Name = 'P0-SK-KEY'; Level = 'BLOCK'; Regex = '\bsk-[A-Za-z0-9_-]{16,}\b'; Lockfile = $true; MaskType = 'secret'; Desc = '疑似第三方 SK API Key' },
    @{ Name = 'P0-AWS-KEY'; Level = 'BLOCK'; Regex = '\bAKIA[0-9A-Z]{16}\b'; Lockfile = $true; MaskType = 'secret'; Desc = '疑似 AWS Access Key' },
    @{ Name = 'P0-GOOGLE-KEY'; Level = 'BLOCK'; Regex = '\bAIza[0-9A-Za-z_-]{35}\b'; Lockfile = $true; MaskType = 'secret'; Desc = '疑似 Google API Key' },
    @{ Name = 'P0-PRIVATE-KEY-HEADER'; Level = 'BLOCK'; Regex = '-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----'; Lockfile = $true; MaskType = 'secret'; Desc = '疑似明文私钥块' },
    @{ Name = 'P0-JWT-TOKEN'; Level = 'BLOCK'; Regex = '\beyJ[A-Za-z0-9_-]{15,}\.[A-Za-z0-9_-]{15,}\.[A-Za-z0-9_-]{10,}\b'; Lockfile = $true; MaskType = 'secret'; Desc = '疑似明文 JWT 令牌' },
    @{ Name = 'P0-URL-CREDS'; Level = 'BLOCK'; Regex = '[a-zA-Z][a-zA-Z0-9+.-]*://[^/\s:@]+:[^/\s@]+@[^\s''"<>]+'; Lockfile = $true; MaskType = 'secret'; Desc = '疑似包含账密的连接 URL' },
    @{ Name = 'P0-SECRET-ASSIGN'; Level = 'BLOCK'; Regex = '(?i)\b(?:ZPAY_KEY|RESEND_API_KEY|DB_PASSWORD|MYSQL_PASSWORD|REDIS_PASSWORD|MASTER_KEY|HMAC_KEY|API_KEY|APP_SECRET)\b\s*[:=]\s*[''"]?([A-Za-z0-9_\-\+/=]{12,})[''"]?'; Lockfile = $false; MaskType = 'assign'; Desc = '疑似硬编码高危密钥赋值' },
    @{ Name = 'P1-WIN-ABS-PATH'; Level = 'BLOCK'; Regex = '(?<![A-Za-z0-9_/:])[A-Za-z]:(?:\\|/(?!/))[^\s''"`<>|;,)]+'; Lockfile = $true; MaskType = 'raw'; Desc = '包含 Windows 本机绝对路径（含正/反斜杠）' },
    @{ Name = 'P1-FILE-URI-PATH'; Level = 'BLOCK'; Regex = 'file:///[A-Za-z]:/[^\s''"`<>)]+'; Lockfile = $true; MaskType = 'raw'; Desc = '包含本地 file:// 绝对路径链接' },
    @{ Name = 'P1-PERSONAL-EMAIL'; Level = 'BLOCK'; Regex = '\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b'; Lockfile = $false; MaskType = 'email'; Desc = '包含非占位个人邮箱地址' },
    @{ Name = 'P1-PRIVATE-IP'; Level = 'BLOCK'; Regex = '\b(?:192\.168\.\d{1,3}\.\d{1,3}|10\.\d{1,3}\.\d{1,3}\.\d{1,3}|172\.(?:1[6-9]|2\d|3[01])\.\d{1,3}\.\d{1,3}|100\.(?:6[4-9]|[7-9]\d|1[01]\d|12[0-7])\.\d{1,3}\.\d{1,3})\b'; Lockfile = $false; MaskType = 'raw'; Desc = '包含内网或 Tailscale IP 地址' },
    @{ Name = 'P1-CN-MOBILE'; Level = 'BLOCK'; Regex = '(?<!\d)1[3-9]\d{9}(?!\d)'; Lockfile = $false; MaskType = 'secret'; Desc = '疑似中国大陆手机号' }
)

function Test-PlaceholderSecret([string]$Val) {
    if ([string]::IsNullOrEmpty($Val)) { return $true }
    $low = $Val.ToLowerInvariant()
    foreach ($kw in @('placeholder', 'example', 'changeme', 'your_', 'dummy', 'fake', 'mock', 'dryrun', 'test_only', 'replace_me')) {
        if ($low.Contains($kw)) { return $true }
    }
    return $false
}

function Scan-FileLines {
    param(
        [string]$FilePath,
        [string]$ContextLabel,
        [string[]]$Lines,
        $AllowlistRules,
        $BlockList,
        $WarnList
    )
    $normPath = $FilePath -replace '\\', '/'
    $isLock = $normPath.EndsWith('pnpm-lock.yaml')
    $isSelfScript = ($normPath -eq 'scripts/check-public-push.ps1')

    for ($i = 0; $i -lt $Lines.Count; $i++) {
        $line = $Lines[$i]
        $lineNo = $i + 1
        if ([string]::IsNullOrWhiteSpace($line)) { continue }

        foreach ($rule in $ContentRules) {
            if ($isLock -and (-not $rule.Lockfile)) { continue }
            if ($isSelfScript -and $line -match 'Regex\s*=') { continue }

            $matches = [regex]::Matches($line, $rule.Regex)
            foreach ($m in $matches) {
                $val = $m.Value
                if ($rule.MaskType -eq 'email') {
                    $dom = ($val.Split('@', 2)[1]).ToLowerInvariant()
                    if (($SafeEmailDomains -contains $dom) -or $dom.EndsWith('.example.com') -or $dom.EndsWith('.example.org') -or $dom.EndsWith('.example.net')) { continue }
                }
                if ($rule.MaskType -eq 'assign') {
                    $captured = $m.Groups[1].Value
                    if (Test-PlaceholderSecret $captured) { continue }
                }
                if (Test-Allowlisted -FilePath $normPath -LineText $line -AllowlistRules $AllowlistRules) {
                    continue
                }

                $disp = switch ($rule.MaskType) {
                    'email' { Mask-Email $val }
                    'secret' { Mask-Text $val 3 }
                    'assign' { Mask-Text $val 4 }
                    default { $val }
                }
                $entry = "[$($rule.Name)] $ContextLabel | ${normPath}:L$lineNo | $($rule.Desc) | 命中=$disp"
                if ($rule.Level -eq 'BLOCK') {
                    $BlockList.Add($entry)
                } else {
                    $WarnList.Add($entry)
                }
            }
        }
    }
}

function Scan-FileName {
    param(
        [string]$FilePath,
        [string]$ContextLabel,
        $BlockList,
        $WarnList
    )
    $normPath = $FilePath -replace '\\', '/'
    foreach ($rule in $ForbiddenFileRules) {
        if ($normPath -match $rule.Regex) {
            $BlockList.Add("[$($rule.Name)] $ContextLabel | $normPath | $($rule.Reason)")
        }
    }
    foreach ($rule in $P2BoundaryFileRules) {
        if ($normPath -match $rule.Regex) {
            $msg = "[$($rule.Name)] $ContextLabel | $normPath | $($rule.Reason)"
            if ($StrictPublic) {
                $BlockList.Add($msg)
            } else {
                $WarnList.Add($msg)
            }
        }
    }
}

function Read-PrePushStdin {
    param(
        [int]$InitialTimeoutMs = 1000,
        [int]$IdleTimeoutMs = 250
    )

    if (-not [Console]::IsInputRedirected) {
        return [PSCustomObject]@{
            Status = 'NotRedirected'
            Text   = ''
        }
    }

    if (-not ('PublicPushStdinHelper' -as [type])) {
        $csharpCode = @'
using System;
using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using Microsoft.Win32.SafeHandles;

public static class PublicPushStdinHelper {
    private const int STD_INPUT_HANDLE = -10;
    private const uint FILE_TYPE_DISK = 0x0001;
    private const uint FILE_TYPE_CHAR = 0x0002;
    private const uint FILE_TYPE_PIPE = 0x0003;

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern IntPtr GetStdHandle(int nStdHandle);

    [DllImport("kernel32.dll")]
    private static extern uint GetFileType(IntPtr hFile);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool PeekNamedPipe(
        IntPtr hNamedPipe,
        IntPtr lpBuffer,
        uint nBufferSize,
        IntPtr lpBytesRead,
        out uint lpTotalBytesAvail,
        IntPtr lpBytesLeftThisMessage);

    public static string ReadNonBlocking(int initialTimeoutMs, int idleTimeoutMs, out string status) {
        if (!Console.IsInputRedirected) {
            status = "NotRedirected";
            return string.Empty;
        }

        IntPtr hIn = GetStdHandle(STD_INPUT_HANDLE);
        if (hIn == IntPtr.Zero || hIn == new IntPtr(-1)) {
            status = "InvalidHandle";
            return string.Empty;
        }

        uint ftype = GetFileType(hIn);
        if (ftype == FILE_TYPE_DISK) {
            status = "DiskFile";
            return Console.In.ReadToEnd();
        }
        if (ftype != FILE_TYPE_PIPE) {
            status = "NonPipe_" + ftype;
            return string.Empty;
        }

        using (SafeFileHandle safeHandle = new SafeFileHandle(hIn, false))
        using (FileStream fs = new FileStream(safeHandle, FileAccess.Read, 4096, false))
        using (MemoryStream ms = new MemoryStream()) {
            byte[] buf = new byte[4096];
            Stopwatch totalSw = Stopwatch.StartNew();
            Stopwatch idleSw = Stopwatch.StartNew();
            bool gotAnyData = false;

            while (true) {
                uint avail = 0;
                bool ok = PeekNamedPipe(hIn, IntPtr.Zero, 0, IntPtr.Zero, out avail, IntPtr.Zero);
                if (!ok) {
                    status = gotAnyData ? "PipeEOF" : "EmptyPipeEOF";
                    break;
                }
                if (avail > 0) {
                    int toRead = (int)Math.Min(avail, (uint)buf.Length);
                    int n = fs.Read(buf, 0, toRead);
                    if (n <= 0) {
                        status = gotAnyData ? "PipeEOF" : "EmptyPipeEOF";
                        break;
                    }
                    ms.Write(buf, 0, n);
                    gotAnyData = true;
                    idleSw.Restart();
                    continue;
                }

                long elapsed = gotAnyData ? idleSw.ElapsedMilliseconds : totalSw.ElapsedMilliseconds;
                int limit = gotAnyData ? idleTimeoutMs : initialTimeoutMs;
                if (elapsed >= limit) {
                    status = gotAnyData ? "PipeIdleDone" : "PipeTimeout";
                    break;
                }
                Thread.Sleep(20);
            }

            return Encoding.UTF8.GetString(ms.ToArray());
        }
    }
}
'@
        Add-Type -TypeDefinition $csharpCode -Language CSharp
    }

    $status = ''
    $rawText = [PublicPushStdinHelper]::ReadNonBlocking($InitialTimeoutMs, $IdleTimeoutMs, [ref]$status)
    if ($null -eq $rawText) { $rawText = '' }
    $cleanText = $rawText.TrimStart([char]0xFEFF)
    return [PSCustomObject]@{
        Status = $status
        Text   = $cleanText
    }
}

function Resolve-PrePushFallbackCommits {
    param(
        [System.Collections.Generic.List[string]]$CommitHashes
    )

    $upRes = Invoke-Git @('rev-parse', '--abbrev-ref', '--symbolic-full-name', '@{u}')
    if ($upRes.ExitCode -eq 0 -and (-not [string]::IsNullOrWhiteSpace($upRes.StdOut))) {
        $upstream = $upRes.StdOut.Trim()
        $revRes = Invoke-Git @('rev-list', "$upstream..HEAD")
        if ($revRes.ExitCode -eq 0) {
            foreach ($h in ($revRes.StdOut -split "`r?`n")) {
                if (-not [string]::IsNullOrWhiteSpace($h)) {
                    $trimmed = $h.Trim()
                    if (-not $CommitHashes.Contains($trimmed)) { $CommitHashes.Add($trimmed) }
                }
            }
            if ($CommitHashes.Count -gt 0) {
                Write-Output "[INFO] 安全回退扫描未推送范围：$upstream..HEAD（共 $($CommitHashes.Count) 个提交）"
                return
            }
            $headRes = Invoke-Git @('rev-parse', 'HEAD')
            if ($headRes.ExitCode -eq 0 -and (-not [string]::IsNullOrWhiteSpace($headRes.StdOut))) {
                $CommitHashes.Add($headRes.StdOut.Trim())
                Write-Output "[INFO] 当前分支相对 $upstream 无未推送提交，安全回退复检最新提交 HEAD"
                return
            }
        }
    }

    $unpushedRes = Invoke-Git @('rev-list', 'HEAD', '--not', '--remotes')
    if ($unpushedRes.ExitCode -eq 0) {
        foreach ($h in ($unpushedRes.StdOut -split "`r?`n")) {
            if (-not [string]::IsNullOrWhiteSpace($h)) {
                $trimmed = $h.Trim()
                if (-not $CommitHashes.Contains($trimmed)) { $CommitHashes.Add($trimmed) }
            }
        }
        if ($CommitHashes.Count -gt 0) {
            Write-Output "[INFO] 未检测到上游跟踪分支，安全回退扫描本地未推送提交（HEAD --not --remotes，共 $($CommitHashes.Count) 个提交）"
            return
        }
    }

    $headOnlyRes = Invoke-Git @('rev-parse', 'HEAD')
    if ($headOnlyRes.ExitCode -eq 0 -and (-not [string]::IsNullOrWhiteSpace($headOnlyRes.StdOut))) {
        $CommitHashes.Add($headOnlyRes.StdOut.Trim())
        Write-Output '[INFO] 未检测到未推送提交，安全回退复检最新提交 HEAD'
    }
}

function Run-SelfTest {
    Write-Output '=== check-public-push 内置防泄密拦截自测 ==='
    $allowlist = Load-Allowlist $AllowlistPath
    $cases = @(
        @{ Name = '拦截假 Resend Key'; File = 'server/demo.yml'; Line = ('resend_key: ' + 're_' + 'FakeTestKey1234567890abcd'); ExpectBlock = $true },
        @{ Name = '拦截假个人 QQ 邮箱'; File = 'docs/note.md'; Line = ('contact: ' + '987654321' + '@' + 'qq.com'); ExpectBlock = $true },
        @{ Name = '拦截 Windows 本机绝对路径（反斜杠）'; File = 'scripts/demo.ps1'; Line = ('JAVA_HOME=' + 'D:' + '\LocalTools\JDK21'); ExpectBlock = $true },
        @{ Name = '拦截 Windows 本机绝对路径（正斜杠）'; File = 'scripts/demo.ps1'; Line = ('CONFIG=' + 'C:' + '/Users/demo/project'); ExpectBlock = $true },
        @{ Name = '拦截明文私钥头'; File = 'deploy/tls.txt'; Line = ('-----BEGIN ' + 'RSA PRIVATE KEY' + '-----'); ExpectBlock = $true },
        @{ Name = '拦截违禁 .env 文件名'; File = '.env.production'; Line = 'PORT=8080'; ExpectBlock = $true; CheckFileName = $true },
        @{ Name = '放行 GitHub noreply 与 example 占位'; File = 'docs/readme.md'; Line = 'author: 254419017+chenyuxuan-official@users.noreply.github.com / buyer@example.com'; ExpectBlock = $false },
        @{ Name = '放行白名单单测夹具'; File = 'server/shop-payment-gateway/src/test/java/cn/mayouye/shop/paymentgateway/ZPayGatewayAdapterTest.java'; Line = 'String raw = "key=SECRET_ABC_123";'; ExpectBlock = $false }
    )

    $failed = 0
    foreach ($c in $cases) {
        $b = New-Object System.Collections.Generic.List[string]
        $w = New-Object System.Collections.Generic.List[string]
        if ($c.CheckFileName) {
            Scan-FileName -FilePath $c.File -ContextLabel 'SelfTest' -BlockList $b -WarnList $w
        } else {
            Scan-FileLines -FilePath $c.File -ContextLabel 'SelfTest' -Lines @($c.Line) -AllowlistRules $allowlist -BlockList $b -WarnList $w
        }
        $blocked = ($b.Count -gt 0)
        if ($blocked -eq $c.ExpectBlock) {
            Write-Output "[PASS] $($c.Name) (blocked=$blocked)"
        } else {
            Write-Output "[FAIL] $($c.Name) (expected blocked=$($c.ExpectBlock), actual=$blocked)"
            $failed++
        }
    }

    # Verify noreply email regex
    $okNoreply = ('254419017+chenyuxuan-official@users.noreply.github.com' -match $NoReplyEmailRegex)
    $badEmail = (('123456' + '@' + 'qq.com') -match $NoReplyEmailRegex)
    if ($okNoreply -and (-not $badEmail)) {
        Write-Output '[PASS] 提交邮箱正则正确放行 noreply 并拒绝个人邮箱'
    } else {
        Write-Output '[FAIL] 提交邮箱正则校验异常'
        $failed++
    }

    # Verify non-blocking PrePush stdin helper returns promptly without hanging
    $probeSw = [System.Diagnostics.Stopwatch]::StartNew()
    $probeRes = Read-PrePushStdin -InitialTimeoutMs 150 -IdleTimeoutMs 50
    $probeSw.Stop()
    if ($probeSw.ElapsedMilliseconds -lt 2000 -and (-not [string]::IsNullOrWhiteSpace($probeRes.Status))) {
        Write-Output "[PASS] PrePush 非阻塞 stdin 探测正常完成（Status=$($probeRes.Status), 耗时=$($probeSw.ElapsedMilliseconds)ms）"
    } else {
        Write-Output "[FAIL] PrePush 非阻塞 stdin 探测异常（Status=$($probeRes.Status), 耗时=$($probeSw.ElapsedMilliseconds)ms）"
        $failed++
    }

    if ($failed -gt 0) {
        Write-Output "=== SelfTest 失败：$failed 项异常 ==="
        exit 1
    }
    Write-Output '=== SelfTest 全部通过 (Exit Code = 0) ==='
    exit 0
}

if ($SelfTest) {
    Run-SelfTest
}

$AllowlistRules = Load-Allowlist $AllowlistPath
$Blocks = New-Object System.Collections.Generic.List[string]
$Warns = New-Object System.Collections.Generic.List[string]

Write-Output "=== 麻油夜宵AI小铺｜推送前隐私与防泄密机械审查 (Target=$Target) ==="

if ($Target -eq 'Staged') {
    $emailRes = Invoke-Git @('config', '--get', 'user.email')
    $curEmail = $emailRes.StdOut.Trim()
    if (-not ($curEmail -match $NoReplyEmailRegex)) {
        $Blocks.Add("[P1-IDENTITY] 本地 Git 提交邮箱不合规（当前=$(Mask-Email $curEmail)），须配置为 GitHub noreply 邮箱（*@users.noreply.github.com）")
    } else {
        Write-Output "[PASS] 本地 Git 提交邮箱合规：$curEmail"
    }

    $stagedFilesRes = Invoke-Git @('diff', '--cached', '--name-only', '--diff-filter=ACMR')
    $stagedFiles = @($stagedFilesRes.StdOut -split "`r?`n" | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
    Write-Output "[INFO] 暂存区待提交文件数：$($stagedFiles.Count)"

    foreach ($f in $stagedFiles) {
        Scan-FileName -FilePath $f -ContextLabel 'Staged' -BlockList $Blocks -WarnList $Warns
        $blobRes = Invoke-Git @('show', ":$f")
        if ($blobRes.ExitCode -eq 0) {
            $lines = $blobRes.StdOut -split "`r?`n"
            Scan-FileLines -FilePath $f -ContextLabel 'Staged' -Lines $lines -AllowlistRules $AllowlistRules -BlockList $Blocks -WarnList $Warns
        }
    }
} else {
    $commitHashes = New-Object System.Collections.Generic.List[string]
    $zeroSha = '0000000000000000000000000000000000000000'

    if ($Target -eq 'PrePush') {
        $stdinRes = Read-PrePushStdin -InitialTimeoutMs $StdinTimeoutMs
        $stdinText = $stdinRes.Text
        $pushLines = @($stdinText -split "`r?`n" | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
        if ($pushLines.Count -eq 0) {
            switch ($stdinRes.Status) {
                'NotRedirected' {
                    Write-Output '[INFO] 检测到手动直接执行 -Target PrePush（stdin 未重定向），跳过阻塞等待。'
                }
                'PipeTimeout' {
                    Write-Output "[INFO] 检测到 -Target PrePush 的 stdin 管道在 ${StdinTimeoutMs}ms 内无 ref 数据到达，已主动结束等待避免挂起。"
                }
                default {
                    Write-Output "[INFO] 检测到 -Target PrePush 未收到有效 ref 行（stdin 状态：$($stdinRes.Status)）。"
                }
            }
            Resolve-PrePushFallbackCommits -CommitHashes $commitHashes
        } else {
            Write-Output "[INFO] 已接收 PrePush ref 更新共 $($pushLines.Count) 条（stdin 状态：$($stdinRes.Status)）"
            foreach ($pl in $pushLines) {
                $parts = $pl.Trim() -split '\s+'
                if ($parts.Count -lt 4) { continue }
                $localSha = $parts[1]
                $remoteSha = $parts[3]
                if ($localSha -eq $zeroSha) { continue }
                if ($remoteSha -eq $zeroSha) {
                    $revRes = Invoke-Git @('rev-list', $localSha, '--not', '--remotes')
                } else {
                    $revRes = Invoke-Git @('rev-list', "$remoteSha..$localSha")
                }
                if ($revRes.ExitCode -ne 0) {
                    $Blocks.Add("[PREPUSH-RANGE] 无法解析待推送 ref 提交范围（$pl）：$($revRes.StdErr.Trim())")
                    continue
                }
                foreach ($h in ($revRes.StdOut -split "`r?`n")) {
                    if (-not [string]::IsNullOrWhiteSpace($h)) {
                        $trimmed = $h.Trim()
                        if (-not $commitHashes.Contains($trimmed)) { $commitHashes.Add($trimmed) }
                    }
                }
            }
        }
    } elseif ($Target -eq 'AllHistory') {
        $revRes = Invoke-Git @('rev-list', '--all')
        foreach ($h in ($revRes.StdOut -split "`r?`n")) {
            if (-not [string]::IsNullOrWhiteSpace($h)) { $commitHashes.Add($h.Trim()) }
        }
    } elseif ($Target -eq 'Head') {
        $revRes = Invoke-Git @('rev-parse', 'HEAD')
        if ($revRes.ExitCode -eq 0 -and (-not [string]::IsNullOrWhiteSpace($revRes.StdOut))) {
            $commitHashes.Add($revRes.StdOut.Trim())
        }
    } elseif ($Target -eq 'Range') {
        if ([string]::IsNullOrWhiteSpace($Range)) {
            Write-Output '[FAIL] -Target Range 必须提供 -Range 参数（例如 origin/main..HEAD）'
            exit 1
        }
        $revRes = Invoke-Git @('rev-list', $Range)
        if ($revRes.ExitCode -ne 0) {
            Write-Output "[FAIL] 无法解析提交范围 $Range : $($revRes.StdErr)"
            exit 1
        }
        foreach ($h in ($revRes.StdOut -split "`r?`n")) {
            if (-not [string]::IsNullOrWhiteSpace($h)) { $commitHashes.Add($h.Trim()) }
        }
    }

    Write-Output "[INFO] 待审查提交数：$($commitHashes.Count)"

    $touchedFiles = New-Object System.Collections.Generic.HashSet[string]

    foreach ($sha in $commitHashes) {
        $metaRes = Invoke-Git @('show', '-s', '--format=%h|%an|%ae|%cn|%ce|%s', $sha)
        $meta = $metaRes.StdOut.Trim()
        $mParts = $meta.Split('|', 6)
        $shortSha = $mParts[0]
        $aEmail = if ($mParts.Count -ge 3) { $mParts[2] } else { '' }
        $cEmail = if ($mParts.Count -ge 5) { $mParts[4] } else { '' }
        $subj = if ($mParts.Count -ge 6) { $mParts[5] } else { '' }

        if ($Audit) {
            Write-Output "  - commit $shortSha | email=$(Mask-Email $aEmail) | $subj"
        }

        if (-not ($aEmail -match $NoReplyEmailRegex)) {
            $Blocks.Add("[P1-IDENTITY] commit $shortSha | Author 邮箱非 GitHub noreply（$(Mask-Email $aEmail)）")
        }
        if (($cEmail -ne $aEmail) -and (-not ($cEmail -match $NoReplyEmailRegex))) {
            $Blocks.Add("[P1-IDENTITY] commit $shortSha | Committer 邮箱非 GitHub noreply（$(Mask-Email $cEmail)）")
        }

        if ($Target -eq 'Head') {
            $treeRes = Invoke-Git @('ls-tree', '-r', '--name-only', $sha)
            foreach ($f in ($treeRes.StdOut -split "`r?`n")) {
                if ([string]::IsNullOrWhiteSpace($f)) { continue }
                $fn = $f.Trim()
                [void]$touchedFiles.Add($fn)
                Scan-FileName -FilePath $fn -ContextLabel "HEAD:$shortSha" -BlockList $Blocks -WarnList $Warns
                $blobRes = Invoke-Git @('show', "${sha}:$fn")
                if ($blobRes.ExitCode -eq 0) {
                    Scan-FileLines -FilePath $fn -ContextLabel "HEAD:$shortSha" -Lines ($blobRes.StdOut -split "`r?`n") -AllowlistRules $AllowlistRules -BlockList $Blocks -WarnList $Warns
                }
            }
        } else {
            $filesRes = Invoke-Git @('diff-tree', '--no-commit-id', '--name-only', '-r', '--root', $sha)
            foreach ($f in ($filesRes.StdOut -split "`r?`n")) {
                if ([string]::IsNullOrWhiteSpace($f)) { continue }
                $fn = $f.Trim()
                [void]$touchedFiles.Add($fn)
                Scan-FileName -FilePath $fn -ContextLabel "commit:$shortSha" -BlockList $Blocks -WarnList $Warns
            }

            $diffRes = Invoke-Git @('show', '--format=', '--unified=0', $sha)
            $curFile = ''
            $addedLines = New-Object System.Collections.Generic.List[string]
            foreach ($dline in ($diffRes.StdOut -split "`r?`n")) {
                if ($dline.StartsWith('+++ b/')) {
                    if ($curFile -and $addedLines.Count -gt 0) {
                        Scan-FileLines -FilePath $curFile -ContextLabel "patch:$shortSha" -Lines $addedLines.ToArray() -AllowlistRules $AllowlistRules -BlockList $Blocks -WarnList $Warns
                        $addedLines.Clear()
                    }
                    $curFile = $dline.Substring(6)
                    continue
                }
                if ($dline.StartsWith('+') -and (-not $dline.StartsWith('+++'))) {
                    $addedLines.Add($dline.Substring(1))
                }
            }
            if ($curFile -and $addedLines.Count -gt 0) {
                Scan-FileLines -FilePath $curFile -ContextLabel "patch:$shortSha" -Lines $addedLines.ToArray() -AllowlistRules $AllowlistRules -BlockList $Blocks -WarnList $Warns
            }
        }
    }

    if ($Audit) {
        Write-Output "[INFO] 涉及文件总数：$($touchedFiles.Count)"
    }
}

$uniqueBlocks = @($Blocks | Select-Object -Unique)
$uniqueWarns = @($Warns | Select-Object -Unique)

if ($uniqueWarns.Count -gt 0) {
    Write-Output ''
    Write-Output "=== [P2 商业/内部边界提醒] 共 $($uniqueWarns.Count) 项（加 -StrictPublic 可升为阻断）==="
    foreach ($w in ($uniqueWarns | Select-Object -First 30)) {
        Write-Output "  [WARN] $w"
    }
    if ($uniqueWarns.Count -gt 30) {
        Write-Output "  ... 其余 $($uniqueWarns.Count - 30) 项已省略"
    }
}

if ($uniqueBlocks.Count -gt 0) {
    Write-Output ''
    Write-Output "=== [BLOCK] 防泄密门禁拦截：共 $($uniqueBlocks.Count) 项 P0/P1 阻断项（已脱敏）==="
    foreach ($b in ($uniqueBlocks | Select-Object -First 40)) {
        Write-Output "  [BLOCK] $b"
    }
    if ($uniqueBlocks.Count -gt 40) {
        Write-Output "  ... 其余 $($uniqueBlocks.Count - 40) 项已省略"
    }
    Write-Output ''
    Write-Output '提示：请先清理上述隐私/密钥或改写历史提交身份后再推送；如需全量复核可运行：'
    Write-Output '  powershell -NoProfile -ExecutionPolicy Bypass -File scripts/check-public-push.ps1 -Target AllHistory -Audit'
    exit 1
}

Write-Output '=== [PASS] 防泄密与隐私检查全部通过 (Exit Code = 0) ==='
exit 0
