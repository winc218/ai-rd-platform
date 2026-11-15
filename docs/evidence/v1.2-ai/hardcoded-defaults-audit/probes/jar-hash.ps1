$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$jar = 'C:\Users\winc2\Documents\deepseek-harness\default-workspace\ai-rd-platform\backend\target\ai-rd-platform-1.0.0.jar'
$z = [System.IO.Compression.ZipFile]::OpenRead($jar)
foreach ($name in @('BOOT-INF/classes/static/assets/index-Cfkx1aN4.js','BOOT-INF/classes/static/assets/index-BS7kGg4l.css')) {
  $e = $z.Entries | Where-Object { $_.FullName -eq $name }
  $s = $e.Open()
  $ms = New-Object System.IO.MemoryStream
  $s.CopyTo($ms)
  $b = $ms.ToArray()
  $h = [System.Security.Cryptography.SHA256]::Create().ComputeHash($b)
  $hex = -join ($h | ForEach-Object { '{0:x2}' -f $_ })
  Write-Output ("{0}  bytes={1}  sha256_16={2}" -f $name, $b.Length, $hex.Substring(0,16))
  $s.Close(); $ms.Close()
}
$z.Dispose()
