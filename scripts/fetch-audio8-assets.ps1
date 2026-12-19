<#
.SYNOPSIS
OPTIONAL developer helper: prefetches the Audio8-TTS-Realistic LiteRT graphs into models/audio8-tts.

.DESCRIPTION
The model weights are intentionally not committed to git. This script downloads
the six files used by the Android engine and verifies their SHA-256 hashes.

.EXAMPLE
powershell -ExecutionPolicy Bypass -File scripts/fetch-audio8-assets.ps1
#>
$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $PSScriptRoot
$dest = Join-Path $root "models/audio8-tts"
$base = "https://huggingface.co/litert-community/Audio8-TTS-Realistic-0.6b/resolve/main"
New-Item -ItemType Directory -Force -Path $dest | Out-Null

$files = @(
    @{ Name = "slow_ar_int8.tflite"; Hash = "8a54c2a1d331e0bb9efa42c98506672ab7739a1d9a77cf54f7d383c8903d882e" },
    @{ Name = "fast_ar_int8.tflite"; Hash = "0a0bc9f0a969c09f9b2af69231a677db3cb93852b2b8a04609413096b5e48ac0" },
    @{ Name = "codec_decoder_fp16_T128.tflite"; Hash = "e1f187dcf29d3caef749af2aaca68039020220c6cb491c2a780faba62f232a79" },
    @{ Name = "codec_decoder_fp16_T192.tflite"; Hash = "21c04bd04ed27c42ec6fc92cf26a854850fc7c8d746fb766cca04bc3640d1b68" },
    @{ Name = "codec_encoder_fp16_10s.tflite"; Hash = "e27deb6663e25919d2149c63ff70e10418f0f341df963d2ae458d1466359a977" },
    @{ Name = "tokenizer.json"; Hash = "f24e08099d45a8adf3f52f5f0b03276e433bb9d689bb15fcbcc48ce58744588b" }
)

foreach ($f in $files) {
    $target = Join-Path $dest $f.Name
    if (Test-Path $target) {
        $actual = (Get-FileHash $target -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($actual -eq $f.Hash) {
            Write-Host "OK (already present) $($f.Name)"
            continue
        }
        Write-Host "Replacing stale $($f.Name)"
        Remove-Item $target -Force
    }
    $tmp = "$target.part"
    Write-Host "GET $($f.Name)"
    & curl.exe -L --fail --retry 5 --retry-delay 3 --retry-all-errors "$base/$($f.Name)" -o $tmp
    if ($LASTEXITCODE -ne 0) { throw "Download failed: $($f.Name)" }
    $actual = (Get-FileHash $tmp -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($actual -ne $f.Hash) {
        Remove-Item $tmp -Force
        throw "SHA-256 mismatch for $($f.Name): got $actual"
    }
    Move-Item -Force $tmp $target
    Write-Host "OK $($f.Name)"
}
Write-Host "All Audio8-TTS assets are present and verified."
