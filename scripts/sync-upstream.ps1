param(
    [switch]$Apply,
    [switch]$PushMain
)

$ErrorActionPreference = "Stop"

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
Set-Location $repoRoot

$remotes = git remote
if ($remotes -notcontains "origin") {
    throw "未找到上游远程仓库 origin (skydeadpeng/hongguo-android-cast)。"
}
if ($remotes -notcontains "myfork") {
    throw "未找到个人远程仓库 myfork (Chan-plus/hongguo-android-cast)。"
}

$dirty = git status --porcelain
if (-not [string]::IsNullOrWhiteSpace($dirty)) {
    throw "当前工作区有未提交改动，请先 commit 或 stash 后再同步上游：`n$dirty"
}

$currentBranch = (git rev-parse --abbrev-ref HEAD).Trim()
Write-Host "当前分支: $currentBranch"
Write-Host "正在拉取上游更新 (git fetch origin)..."
git fetch origin
if ($LASTEXITCODE -ne 0) {
    throw "git fetch origin 失败，请检查网络连接。"
}

$aheadCount = [int](git rev-list --count HEAD..origin/main).Trim()
if ($aheadCount -eq 0) {
    Write-Host "✅ 当前分支已包含上游 origin/main 的全部更新，无需合并。"
    exit 0
}

Write-Host ""
Write-Host "发现上游新增 $aheadCount 个提交："
git log --oneline -n 30 HEAD..origin/main

if (-not $Apply) {
    Write-Host ""
    Write-Host "当前为只读预览模式。确认无误后，请运行："
    Write-Host "  powershell -ExecutionPolicy Bypass -File scripts\sync-upstream.ps1 -Apply"
    Write-Host "如需同时更新并推送纯净 main 分支到个人仓库，可追加 -PushMain。"
    exit 0
}

Write-Host ""
Write-Host "正在合并 origin/main 到 $currentBranch ..."
git merge origin/main --no-edit
if ($LASTEXITCODE -ne 0) {
    Write-Host ""
    Write-Host "⚠️ 合并出现冲突，以下文件需要手动确认："
    git diff --name-only --diff-filter=U
    Write-Host ""
    Write-Host "冲突处理提示："
    Write-Host "  - android/app/build.gradle：保留 tvNative 的 1.x.y 定制版本与版本参数覆盖逻辑"
    Write-Host "  - UpdatePolicy.java：保留 TV_NATIVE_REPOSITORY = 'Chan-plus/hongguo-android-cast' 与 ota 分支常量"
    Write-Host "  - TvNativeActivity.java：保留 菜喵红果 标题与分组下载/导出功能"
    Write-Host "解决后执行: git add . ; git commit --no-edit ; git push myfork $currentBranch"
    Write-Host "如需放弃本次合并: git merge --abort"
    exit 1
}

if ($PushMain) {
    Write-Host ""
    Write-Host "正在同步纯净 main 分支并推送到 myfork/main ..."
    git fetch origin main:main
    if ($LASTEXITCODE -ne 0) {
        throw "更新本地 main 分支失败（请确保本地 main 未包含自定义提交）。"
    }
    $env:GCM_INTERACTIVE = "never"
    $env:GIT_TERMINAL_PROMPT = "0"
    git push myfork main
    if ($LASTEXITCODE -ne 0) {
        throw "推送 myfork/main 失败。"
    }
}

Write-Host ""
Write-Host "✅ 上游合并完成！下一步可执行："
Write-Host "  git push myfork $currentBranch"
Write-Host "推送后 GitHub Actions 会自动编译测试，确认绿色后即可在 Actions -> Release 菜喵红果 TV (OTA) 发布新版。"
