param(
    [switch]$SkipFrontend,
    [switch]$SkipSecurityCheck
)

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

$ShopRoot = Split-Path -Parent $PSScriptRoot
if ($env:SHOP_JDK21_HOME -and (Test-Path -LiteralPath $env:SHOP_JDK21_HOME)) {
    $env:JAVA_HOME = $env:SHOP_JDK21_HOME
}
$env:MAVEN_OPTS = '-Dfile.encoding=UTF-8'

Write-Output '=== [1/4] 后端 Java 21 编译、单测与真实 OpenAPI 导出 ==='
& mvn -B -f (Join-Path $ShopRoot 'server\pom.xml') test '-Dfile.encoding=UTF-8' '-Dshop.openapi.export=true'
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

if (-not $SkipFrontend) {
    Write-Output '=== [2/4] OpenAPI 同步生成 packages/api-types 并校验零漂移 ==='
    Push-Location $ShopRoot
    try {
        & pnpm --filter @shop/api-types run generate
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

        Write-Output '=== [3/4] 双前端 TypeScript 检查与 Vite 打包 ==='
        & pnpm run typecheck
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

        & pnpm run build
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    } finally {
        Pop-Location
    }
}

if (-not $SkipSecurityCheck) {
    Write-Output '=== [4/4] 公开仓防泄密与隐私合规机械校验 ==='
    & powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $PSScriptRoot 'check-public-push.ps1') -Target AllHistory -StrictPublic
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    $OuterGovScript = Join-Path (Split-Path -Parent $ShopRoot) 'scripts\verify-governance.ps1'
    if (Test-Path -LiteralPath $OuterGovScript -PathType Leaf) {
        Write-Output '=== [附加] 检测到外层私有工作区治理脚本，联动执行治理校验 ==='
        & powershell -NoProfile -ExecutionPolicy Bypass -File $OuterGovScript
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    }
}

Write-Output '=== verify-all 全部通过 (Exit Code = 0) ==='
exit 0
