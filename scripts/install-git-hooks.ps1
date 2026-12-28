[CmdletBinding()]
param(
    [string]$GitHubUser = '',
    [string]$GitHubId = ''
)

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

$RepoRoot = Split-Path -Parent $PSScriptRoot
Push-Location $RepoRoot
try {
    & git config --local core.hooksPath .githooks
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    Write-Output '[PASS] 已启用仓库受控钩子目录：core.hooksPath = .githooks'

    if ($GitHubUser -and $GitHubId) {
        $noreply = "${GitHubId}+${GitHubUser}@users.noreply.github.com"
        & git config --local user.name $GitHubUser
        & git config --local user.email $noreply
        Write-Output "[PASS] 已配置本仓匿名提交身份：$GitHubUser <$noreply>"
    }

    $curEmail = (& git config --get user.email)
    if ($curEmail -match '^(\d+\+)?[A-Za-z0-9-]+@users\.noreply\.github\.com$') {
        Write-Output "[PASS] 当前提交邮箱符合 GitHub noreply 规范：$curEmail"
    } else {
        Write-Output '[WARN] 当前提交邮箱非 GitHub noreply，请传入 -GitHubUser 与 -GitHubId 配置本地匿名邮箱'
    }
} finally {
    Pop-Location
}
exit 0
