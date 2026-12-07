[CmdletBinding()]
param(
    [string]$BaseUrl = "http://localhost:8080/api",
    [string]$Username = "demo_reader",
    [string]$Password = "demo_reader_123",
    [switch]$GenerateOnly,
    [string]$OutputDirectory = (Join-Path ([IO.Path]::GetTempPath()) "readin-demo")
)

$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

function New-DemoEpub {
    param([string]$SourceDirectory, [string]$OutputPath)

    $source = (Resolve-Path -LiteralPath $SourceDirectory).Path
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $OutputPath) | Out-Null
    if (Test-Path -LiteralPath $OutputPath) { Remove-Item -LiteralPath $OutputPath -Force }

    $archive = [IO.Compression.ZipFile]::Open($OutputPath, [IO.Compression.ZipArchiveMode]::Create)
    try {
        $mimetype = $archive.CreateEntry("mimetype", [IO.Compression.CompressionLevel]::NoCompression)
        $writer = [IO.StreamWriter]::new($mimetype.Open(), [Text.UTF8Encoding]::new($false))
        try { $writer.Write("application/epub+zip") } finally { $writer.Dispose() }

        Get-ChildItem -LiteralPath $source -Recurse -File | ForEach-Object {
            $relative = [IO.Path]::GetRelativePath($source, $_.FullName).Replace("\", "/")
            $entry = $archive.CreateEntry($relative, [IO.Compression.CompressionLevel]::Optimal)
            $input = [IO.File]::OpenRead($_.FullName)
            $output = $entry.Open()
            try { $input.CopyTo($output) } finally { $output.Dispose(); $input.Dispose() }
        }
    }
    finally {
        $archive.Dispose()
    }
}

function Invoke-Api {
    param(
        [string]$Method,
        [string]$Path,
        [object]$Body,
        [hashtable]$Form,
        [string]$Token
    )

    $parameters = @{
        Method = $Method
        Uri = "$BaseUrl$Path"
        ContentType = "application/json"
    }
    if ($Token) { $parameters.Headers = @{ Authorization = "Bearer $Token" } }
    if ($null -ne $Body) { $parameters.Body = ($Body | ConvertTo-Json -Depth 12 -Compress) }
    if ($Form) {
        $parameters.Remove("ContentType")
        $parameters.Form = $Form
    }

    $response = Invoke-RestMethod @parameters -TimeoutSec 120
    if ($response.code -ne 200) { throw "$Method $Path failed: $($response.message)" }
    return $response.data
}

function Find-OwnedBook {
    param([string]$Title, [string]$Token)
    $keyword = [Uri]::EscapeDataString($Title)
    $page = Invoke-Api GET "/books?page=1&size=10&keyword=$keyword" $null $null $Token
    return $page.records | Where-Object { $_.title -eq $Title } | Select-Object -First 1
}

$booksRoot = Join-Path $PSScriptRoot "books"
New-Item -ItemType Directory -Force -Path $OutputDirectory | Out-Null
$slowReading = Join-Path $OutputDirectory "slow-reading.epub"
$nightLibrary = Join-Path $OutputDirectory "night-library.epub"
New-DemoEpub (Join-Path $booksRoot "slow-reading") $slowReading
New-DemoEpub (Join-Path $booksRoot "night-library") $nightLibrary

if ($GenerateOnly) {
    Get-Item $slowReading, $nightLibrary | Select-Object FullName, Length
    return
}

$credentials = @{ username = $Username; password = $Password; nickname = "Demo Reader" }
try {
    Invoke-Api POST "/auth/register" $credentials | Out-Null
} catch {
    Write-Host "Demo account already exists; using login."
}
$session = Invoke-Api POST "/auth/login" @{ username = $Username; password = $Password }
$token = $session.token

$slowBook = Find-OwnedBook "慢读练习" $token
if (-not $slowBook) { $slowBook = Invoke-Api POST "/books/upload" $null @{ file = Get-Item $slowReading } $token }
$nightBook = Find-OwnedBook "夜的图书馆" $token
if (-not $nightBook) { $nightBook = Invoke-Api POST "/books/upload" $null @{ file = Get-Item $nightLibrary } $token }

foreach ($book in @($slowBook, $nightBook)) {
    $ready = $false
    for ($attempt = 0; $attempt -lt 90; $attempt++) {
        $parse = Invoke-Api GET "/books/$($book.id)/parse-status" $null $null $token
        if ($parse.status -eq "READY") { $ready = $true; break }
        if ($parse.status -eq "FAILED") { throw "Demo EPUB indexing failed: $($parse.errorMessage)" }
        Start-Sleep -Seconds 2
    }
    if (-not $ready) { throw "Timed out waiting for $($book.title) indexing" }
}

$now = [DateTimeOffset]::Now
for ($offset = 6; $offset -ge 0; $offset--) {
    $localStart = $now.DateTime.Date.AddDays(-$offset).AddHours(20).AddMinutes(15)
    $started = [DateTimeOffset]::new($localStart, $now.Offset)
    $body = @{
        clientSessionId = [guid]::NewGuid().ToString()
        startedAt = $started.ToString("o")
        readDate = $started.ToString("yyyy-MM-dd")
        durationSeconds = 900 + (6 - $offset) * 180
        timezoneOffsetMinutes = [int]$now.Offset.TotalMinutes
    }
    Invoke-Api POST "/books/$($slowBook.id)/sessions" $body $null $token | Out-Null
}

$progress = @{
    cfi = "epubcfi(/6/6!/4/2)"
    progressPercent = 38
    spineIndex = 2
    clientUpdatedAt = $now.ToString("o")
}
Invoke-Api PUT "/books/$($nightBook.id)/progress" $progress $null $token | Out-Null

$notes = @(
    @{
        cfiRange = "epubcfi(/6/4!/4/2)"
        quoteText = "慢读不是故意拖延，而是允许一个句子停留。"
        chapterTitle = "第一章 把速度放慢"
        noteContent = "速度放慢以后，判断才有机会参与。"
        color = "BLUE"
    },
    @{
        cfiRange = "epubcfi(/6/6!/4/2)"
        quoteText = "笔记的价值不是替记忆归档，而是给未来的自己留下一条可以重新进入的线索。"
        chapterTitle = "第二章 记忆的索引"
        noteContent = "这与页边批注是同一个问题：如何让未来的自己重新进入。"
        color = "YELLOW"
    }
)
Invoke-Api POST "/books/$($slowBook.id)/notes" $notes[0] $null $token | Out-Null
Invoke-Api POST "/books/$($nightBook.id)/notes" $notes[1] $null $token | Out-Null

Invoke-Api POST "/profile/preferences" @{ type = "TOPIC"; value = "阅读方法"; stance = "LIKE" } $null $token | Out-Null
Invoke-Api POST "/profile/preferences" @{ type = "READING_WINDOW"; value = "晚间"; stance = "LIKE" } $null $token | Out-Null
Invoke-Api POST "/profile/refresh" @{ requestId = [guid]::NewGuid().ToString() } $null $token | Out-Null

try {
    Invoke-Api POST "/reading/reviews" @{ period = "WEEK"; date = $now.ToString("yyyy-MM-dd") } $null $token | Out-Null
} catch {
    Write-Warning "Weekly reflection was not generated: $($_.Exception.Message)"
}

try {
    $active = Invoke-Api GET "/plans/active" $null $null $token
    if ($null -eq $active) {
        $proposal = Invoke-Api POST "/plans/proposals" @{
            requestId = [guid]::NewGuid().ToString()
            startDate = $now.ToString("yyyy-MM-dd")
            days = 7
            dailyMinutes = 20
            selectedBookIds = @($nightBook.id)
        } $null $token
        Invoke-Api POST "/plans/proposals/$($proposal.id)/confirm" $null $null $token | Out-Null
    }
} catch {
    Write-Warning "Reading plan was not created: $($_.Exception.Message)"
}

Write-Host ""
Write-Host "Read/In demo is ready."
Write-Host "Username: $Username"
Write-Host "Password: $Password"
Write-Host "Books: $($slowBook.title), $($nightBook.title)"
Write-Host "Cross-book Echo generation may continue in the background."
