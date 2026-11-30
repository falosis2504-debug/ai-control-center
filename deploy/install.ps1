# AI Control Center - agent installer for Windows (PowerShell 5.1+ / 7).
# STATUS: written to mirror install.sh but NOT verified on Windows in the build environment. Review before use.
#   .\deploy\install.ps1 -Url http://ctrl.internal:8080 -TokenFile $HOME\acc-token [-ClaudeHooks] [-Mcp]
#   .\deploy\install.ps1 -Uninstall
param(
  [string]$Url = "http://localhost:8080",
  [string]$TokenFile = "",
  [switch]$ClaudeHooks,
  [switch]$Mcp,
  [switch]$Uninstall,
  [string]$Source = (Join-Path (Split-Path -Parent $PSScriptRoot) "agent")
)
$ErrorActionPreference = "Stop"
$AccHome = if ($env:ACC_HOME) { $env:ACC_HOME } else { Join-Path $HOME ".acc" }
$Manifest = Join-Path $AccHome "install-manifest.json"
$Acc = Join-Path $AccHome "venv\Scripts\acc.exe"
function Say($m) { Write-Host "==> $m" }
function Record($type, $fields) {
  $m = if (Test-Path $Manifest) { Get-Content $Manifest -Raw | ConvertFrom-Json } else { [pscustomobject]@{ changes = @() } }
  $entry = [pscustomobject](@{ type = $type; at = (Get-Date -Format s) } + $fields)
  $m.changes = @($m.changes) + $entry
  $m | ConvertTo-Json -Depth 5 | Set-Content $Manifest
}

if ($Uninstall) {
  if (-not (Test-Path $Manifest)) { throw "no install manifest at $Manifest" }
  $changes = (Get-Content $Manifest -Raw | ConvertFrom-Json).changes
  [array]::Reverse($changes)
  foreach ($c in $changes) {
    switch ($c.type) {
      "claude_hooks" { if (Test-Path $Acc) { & $Acc uninstall-hooks claude --scope user | Out-Null; Say "removed Claude Code hooks" } }
      "claude_mcp"   { if (Get-Command claude -ErrorAction SilentlyContinue) { claude mcp remove acc --scope user | Out-Null; Say "removed MCP server" } }
      "config"       { if ($c.backup -and (Test-Path $c.backup)) { Move-Item -Force $c.backup $c.path; Say "restored $($c.path)" } else { Remove-Item -Force -ErrorAction SilentlyContinue $c.path } }
      "venv"         { Remove-Item -Recurse -Force -ErrorAction SilentlyContinue $c.path; Say "removed $($c.path)" }
    }
  }
  Remove-Item $Manifest
  Say "uninstall complete"; exit 0
}

New-Item -ItemType Directory -Force $AccHome | Out-Null
$py = (Get-Command python -ErrorAction SilentlyContinue) ?? (Get-Command py -ErrorAction SilentlyContinue)
if (-not $py) { throw "Python >= 3.9 is required" }
foreach ($t in "git","claude","codex","gemini") { if (Get-Command $t -ErrorAction SilentlyContinue) { Say "found $t" } else { Say "not found: $t" } }

if (-not (Test-Path (Join-Path $AccHome "venv"))) { & $py.Source -m venv (Join-Path $AccHome "venv"); Record "venv" @{ path = (Join-Path $AccHome "venv") } }
& (Join-Path $AccHome "venv\Scripts\pip.exe") install -q "$Source[mcp]"
Say "installed $(& $Acc --version)"

$cfg = Join-Path $AccHome "config.json"; $backup = ""
if (Test-Path $cfg) { $backup = "$cfg.bak-$(Get-Date -Format yyyyMMddHHmmss)"; Copy-Item $cfg $backup }
$token = if ($TokenFile) { (Get-Content $TokenFile -Raw).Trim() } elseif ($env:ACC_TOKEN) { $env:ACC_TOKEN } else { Read-Host "Agent token" -AsSecureString | ConvertFrom-SecureString -AsPlainText }
$env:ACC_TOKEN = $token; & $Acc login --url $Url | Out-Null; Remove-Item Env:\ACC_TOKEN
Record "config" @{ path = $cfg; backup = $backup }
& $Acc whoami | Out-Null; if ($LASTEXITCODE -ne 0) { throw "cannot reach control plane at $Url" }
Say "connected to $Url"

if (Get-Command claude -ErrorAction SilentlyContinue) {
  if ($ClaudeHooks) { & $Acc install-hooks claude --scope user --command "`"$Acc`" hook claude" | Out-Null; Record "claude_hooks" @{ path = "$HOME\.claude\settings.json" }; Say "Claude Code hooks registered" }
  if ($Mcp) { claude mcp add --scope user acc -- $Acc mcp | Out-Null; Record "claude_mcp" @{ name = "acc" }; Say "MCP server registered" }
}
Say "collector: run '$Acc collect' (e.g. via Task Scheduler at logon)"
Say "rollback: .\deploy\install.ps1 -Uninstall"
