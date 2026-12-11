param(
    [ValidateSet('EXPENSE','PAYMENT','PROCUREMENT','INVENTORY','ASSET','BUDGET')]
    [string]$BusinessType = 'EXPENSE',
    [string]$BaseUrl = 'http://127.0.0.1:8080'
)
$ErrorActionPreference = 'Stop'
$samples = Get-Content -Raw -Encoding UTF8 (Join-Path $PSScriptRoot 'approvals.json') | ConvertFrom-Json
$sample = $samples.$BusinessType
function Send-Json($path, $value) {
    $body = [Text.Encoding]::UTF8.GetBytes(($value | ConvertTo-Json -Depth 10))
    Invoke-RestMethod -Method Post -Uri "$BaseUrl/mock/$path" -ContentType 'application/json; charset=utf-8' -Body $body
}
$event = Send-Json 'events' $sample
$approval = Invoke-RestMethod "$BaseUrl/mock/approvals/$($event.instanceId)"
$document = Send-Json 'documents' @{instanceId=$approval.instanceId; businessType=$approval.businessType; fields=$approval.fields}
$result = Invoke-RestMethod "$BaseUrl/mock/documents/$($document.documentNo)"
if ($result.source.instanceId -ne $sample.instanceId -or $result.status -ne 'SAVED') {
    throw 'Unexpected document response'
}
$result | ConvertTo-Json -Depth 10
