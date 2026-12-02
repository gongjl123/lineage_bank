param([string]$OutputDirectory = 'var/word-api-guide-20261110/render', [string]$DocumentPath = 'docs/内网集成页面与接口文档.docx')
$ErrorActionPreference = 'Stop'
$taskRoot = Split-Path -Parent $PSScriptRoot
$taskDocument = Join-Path $taskRoot $DocumentPath
$taskRenderDir = Join-Path $taskRoot $OutputDirectory
New-Item -ItemType Directory -Path $taskRenderDir -Force | Out-Null
$taskPdf = Join-Path $taskRenderDir 'word-preview.pdf'
$taskWord = $null
$taskOpened = $null
try {
    $taskWord = New-Object -ComObject Word.Application
    $taskWord.Visible = $false
    $taskWord.DisplayAlerts = 0
    $taskOpened = $taskWord.Documents.Open($taskDocument, $false, $true, $false)
    $taskOpened.Repaginate()
    $taskPages = $taskOpened.ComputeStatistics(2)
    $taskOpened.ExportAsFixedFormat($taskPdf, 17)
    Write-Output ('Rendered with Microsoft Word: ' + $taskPages + ' pages')
} finally {
    if ($null -ne $taskOpened) { $taskOpened.Close(0) }
    if ($null -ne $taskWord) { $taskWord.Quit() }
    if ($null -ne $taskOpened) { [System.Runtime.InteropServices.Marshal]::ReleaseComObject($taskOpened) | Out-Null }
    if ($null -ne $taskWord) { [System.Runtime.InteropServices.Marshal]::ReleaseComObject($taskWord) | Out-Null }
}
