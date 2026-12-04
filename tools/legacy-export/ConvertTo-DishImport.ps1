<#
.SYNOPSIS
  Turns a JSON export of bolus_ai's saved dishes into the import file of Mis platos (ADR 0041, format bolus-ai-dishes/1).

.DESCRIPTION
  The JSON is the result of this read-only query on bolus_ai's database (run with a read-only transaction):

    SELECT json_agg(json_build_object('id', id, 'name', name, 'carbs', carbs, 'fat', fat, 'protein', protein,
           'fiber', fiber, 'notes', notes) ORDER BY created_at)
    FROM favorite_foods WHERE user_id = '<owner>';

  Values are written as stored: a number keeps its text (0 stays 0), a NULL is left out and becomes «Sin dato» in
  Next. The output holds personal data: keep it out of the repository and delete it after the import.
  It also prints a canonical digest that the same query can reproduce in SQL, to prove nothing changed on the way:

    SELECT count(*), md5(string_agg(id::text || '|' || name || '|' || coalesce(carbs::text, '') || '|' ||
           coalesce(fat::text, '') || '|' || coalesce(protein::text, '') || '|' || coalesce(fiber::text, '') || '|' ||
           coalesce(notes, '<null>'), E'\n' ORDER BY created_at))
    FROM favorite_foods WHERE user_id = '<owner>';
#>
param(
    [Parameter(Mandatory)] [string] $Json,
    [Parameter(Mandatory)] [string] $Out,
    [Parameter(Mandatory)] [ValidatePattern('^[0-9a-f]{40}$')] [string] $LegacySha
)
$ErrorActionPreference = 'Stop'
$utf8 = [Text.UTF8Encoding]::new($false)
$dishes = [IO.File]::ReadAllText((Resolve-Path $Json), $utf8) | ConvertFrom-Json
$inv = [Globalization.CultureInfo]::InvariantCulture

function Esc([string] $s) { $s.Replace('\', '\\').Replace("`r`n", "`n").Replace("`r", "`n").Replace("`n", '\n') }
function Num($v) { if ($null -eq $v) { $null } else { ([double] $v).ToString('R', $inv) } }

$blocks = @("format=bolus-ai-dishes/1`nlegacy_sha=$LegacySha`nexported_at=$([DateTime]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ'))")
$canon = foreach ($d in $dishes) {
    $lines = @("legacy_id=$($d.id)", "name=$(Esc $d.name)")
    foreach ($k in 'carbs', 'fat', 'protein', 'fiber') { $n = Num $d.$k; if ($null -ne $n) { $lines += "$k=$n" } }
    if ($null -ne $d.notes) { $lines += "notes=$(Esc $d.notes)" }
    $blocks += ($lines -join "`n")
    $n = { param($v) if ($null -eq $v) { '' } else { Num $v } }
    $notes = if ($null -eq $d.notes) { '<null>' } else { $d.notes }
    "$($d.id)|$($d.name)|$(& $n $d.carbs)|$(& $n $d.fat)|$(& $n $d.protein)|$(& $n $d.fiber)|$notes"
}
[IO.File]::WriteAllText($Out, ($blocks -join "`n`n") + "`n", $utf8)
$md5 = [Security.Cryptography.MD5]::Create().ComputeHash($utf8.GetBytes(($canon -join "`n")))
Write-Output "dishes=$($dishes.Count) md5=$(($md5 | ForEach-Object { $_.ToString('x2') }) -join '')"
