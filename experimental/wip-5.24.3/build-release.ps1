Set-Location "C:\Users\Rogie\AndroidStudioProjects\Elysium"
$release = "C:\Users\Rogie\AndroidStudioProjects\Elysium\build\release"
New-Item -ItemType Directory -Force $release | Out-Null
Get-ChildItem $release -Filter "Schnitt-5.27.10-*.apk" | Remove-Item -Force
$jobs = @(
    @("Foss", "arm64-v8a", "Schnitt-5.27.10-foss.apk"),
    @("Foss", "armeabi-v7a", "Schnitt-5.27.10-foss-armeabi-v7a.apk"),
    @("Foss", "universal", "Schnitt-5.27.10-foss-universal.apk"),
    @("Compat", "arm64-v8a", "Schnitt-5.27.10-compatible.apk"),
    @("Compat", "armeabi-v7a", "Schnitt-5.27.10-compatible-armeabi-v7a.apk")
)
foreach ($job in $jobs) {
    $flavour, $abi, $name = $job
    if ($flavour -eq "Foss") { $task = "assembleFossRelease" } else { $task = "assembleCompatRelease" }
    Write-Output "=== Building $name ($flavour $abi)"
    .\gradlew.bat "-PamAbi=$abi" ":app:$task" --console=plain *> "C:\Users\Rogie\AndroidStudioProjects\Elysium\_rel15_$name.log"
    if ($LASTEXITCODE -ne 0) { throw "build failed: $name" }
    if ($flavour -eq "Foss") { $out = "android\build\outputs\apk\foss\release\app-foss-release.apk" } else { $out = "android\build\outputs\apk\compat\release\app-compat-release.apk" }
    Copy-Item -Force $out (Join-Path $release $name)
    Write-Output "=== Saved $name"
}
$apks = Get-ChildItem $release -Filter "Schnitt-5.27.10-*.apk" | Sort-Object Name
$lines = $apks | ForEach-Object { "$((Get-FileHash $_.FullName -Algorithm SHA256).Hash.ToLower())  $($_.Name)" }
Set-Content -NoNewline -Encoding ASCII (Join-Path $release "SHA256SUMS.txt") (($lines -join "`n") + "`n")
Write-Output "=== All release APKs are ready"
