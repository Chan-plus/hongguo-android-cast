param(
    [string]$OutDir = "D:\projects\caimiao-signing",
    [string]$Alias = "caimiao",
    [string]$StorePassword = "",
    [string]$KeyPassword = ""
)

$ErrorActionPreference = "Stop"

# Refuse creating keys inside the git repository
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$resolvedOut = [System.IO.Path]::GetFullPath($OutDir)
if ($resolvedOut.StartsWith($repoRoot, [System.StringComparison]::OrdinalIgnoreCase)) {
    throw "拒绝在 Git 仓库目录内生成签名密钥：$resolvedOut 。请指定仓库外目录（例如 D:\projects\caimiao-signing）。"
}

# Locate keytool.exe
$keytool = $null
if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME "bin\keytool.exe"))) {
    $keytool = Join-Path $env:JAVA_HOME "bin\keytool.exe"
}
if (-not $keytool) {
    $adoptium = "C:\Program Files\Eclipse Adoptium\jdk-11.0.24.8-hotspot\bin\keytool.exe"
    if (Test-Path $adoptium) { $keytool = $adoptium }
}
if (-not $keytool) {
    $cmd = Get-Command keytool -ErrorAction SilentlyContinue
    if ($cmd) { $keytool = $cmd.Source }
}
if (-not $keytool) {
    throw "未找到 keytool.exe，请安装 JDK 或设置 JAVA_HOME 环境变量。"
}

function New-RandomPassword {
    $chars = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    $bytes = New-Object byte[] 24
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    $sb = New-Object System.Text.StringBuilder
    foreach ($b in $bytes) {
        [void]$sb.Append($chars[$b % $chars.Length])
    }
    return $sb.ToString()
}

if ([string]::IsNullOrEmpty($StorePassword)) {
    $StorePassword = New-RandomPassword
}
if ([string]::IsNullOrEmpty($KeyPassword)) {
    $KeyPassword = $StorePassword
}

New-Item -ItemType Directory -Path $resolvedOut -Force | Out-Null
$keystorePath = Join-Path $resolvedOut "caimiao-release.jks"
if (Test-Path $keystorePath) {
    throw "签名文件已存在：$keystorePath 。为防止覆盖导致无法升级旧版应用，已中止。"
}

Write-Host "Using keytool: $keytool"
& $keytool -genkeypair -v `
    -keystore $keystorePath `
    -storetype JKS `
    -alias $Alias `
    -keyalg RSA `
    -keysize 2048 `
    -validity 10000 `
    -storepass $StorePassword `
    -keypass $KeyPassword `
    -dname "CN=CaimiaoHongguo,OU=TV,O=Chan-plus,C=CN"
if ($LASTEXITCODE -ne 0) {
    throw "keytool 生成密钥失败，退出码：$LASTEXITCODE"
}

$rawBytes = [System.IO.File]::ReadAllBytes($keystorePath)
$base64 = [System.Convert]::ToBase64String($rawBytes)
$b64Path = Join-Path $resolvedOut "HONGGUO_RELEASE_KEYSTORE_BASE64.txt"
[System.IO.File]::WriteAllText($b64Path, $base64, (New-Object System.Text.UTF8Encoding($false)))

$certInfo = & $keytool -list -v -keystore $keystorePath -alias $Alias -storepass $StorePassword 2>&1 | Out-String
$sha256Match = [regex]::Match($certInfo, "SHA256:\s*([0-9A-Fa-f:]+)")
$sha256Hex = if ($sha256Match.Success) { $sha256Match.Groups[1].Value.Replace(":", "").ToLower() } else { "（请使用 keytool -list -v 查看）" }

$readmePath = Join-Path $resolvedOut "GITHUB_SECRETS_README.txt"
$readme = @"
============================================================
菜喵红果 TV 固定正式签名密钥 · GitHub Secrets 配置说明
============================================================

⚠️ 重要提醒：
1. 请务必妥善备份本目录下的 caimiao-release.jks 和本文件（例如加密压缩存网盘/U盘）。
2. 绝对不要将本目录下的任何文件提交到 Git 或发给他人。
3. 以后每次发布新版本都必须使用这同一份密钥，否则用户电视端 OTA 会因签名不一致而拒绝更新！

请在 GitHub 仓库打开：
  https://github.com/Chan-plus/hongguo-android-cast/settings/secrets/actions
点击 "New repository secret"，依次添加以下 4 个 Secret：

1) Name:  HONGGUO_RELEASE_KEYSTORE_BASE64
   Value: 复制同目录下 HONGGUO_RELEASE_KEYSTORE_BASE64.txt 的全部内容（单行无换行）

2) Name:  HONGGUO_RELEASE_STORE_PASSWORD
   Value: $StorePassword

3) Name:  HONGGUO_RELEASE_KEY_ALIAS
   Value: $Alias

4) Name:  HONGGUO_RELEASE_KEY_PASSWORD
   Value: $KeyPassword

证书 SHA-256 指纹（用于核对 Release 页面）：
  $sha256Hex
============================================================
"@
[System.IO.File]::WriteAllText($readmePath, $readme, (New-Object System.Text.UTF8Encoding($false)))

Write-Host ""
Write-Host "✅ 已生成固定签名密钥：$keystorePath"
Write-Host "✅ Base64 文本已写入：$b64Path"
Write-Host "✅ GitHub Secrets 填写说明：$readmePath"
Write-Host "🔑 证书 SHA-256 指纹：$sha256Hex"
Write-Host "⚠️ 请务必备份上述目录，不要提交到 Git！"
