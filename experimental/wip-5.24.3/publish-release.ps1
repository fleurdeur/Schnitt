$pub = "C:\Users\Rogie\AndroidStudioProjects\Elysium\build\publish-5.27.10"
$target = $args[0]
gh release create v5.27.10 --repo fleurdeur/Schnitt --target $target --title "Schnitt 5.27.10" --notes-file "C:\Users\Rogie\AndroidStudioProjects\Elysium\shared\assets\whats-new\5.27.10.md" (Join-Path $pub "app-arm64-v8a.apk") (Join-Path $pub "app-armeabi-v7a.apk") (Join-Path $pub "app-universal.apk") (Join-Path $pub "app-compatible-arm64-v8a.apk") (Join-Path $pub "app-compatible-armeabi-v7a.apk") (Join-Path $pub "Schnitt-5.27.10-foss.apk") (Join-Path $pub "Schnitt-5.27.10-compatible.apk") (Join-Path $pub "Schnitt-5.27.10-compatible-32bit.apk") (Join-Path $pub "SHA256SUMS.txt")
Write-Output "EXIT=$LASTEXITCODE"
