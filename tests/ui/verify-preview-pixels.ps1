$ErrorActionPreference='Stop'
$project=Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$qa=Join-Path $project 'build/qa/experience-063/mobile-images'
$reportPath=Join-Path $qa 'ui-results.json'
$report=Get-Content -LiteralPath $reportPath -Raw -Encoding utf8 | ConvertFrom-Json
Add-Type -AssemblyName System.Drawing
$bitmap=[System.Drawing.Bitmap]::new((Join-Path $qa 'images-release.png'))
try {
    $b=$report.preview_bounds
    $x1=[double]$b[0];$y1=[double]$b[1];$width=[double]$b[2]-$x1;$height=[double]$b[3]-$y1
    # FIT_CENTER with symmetric padding. Quarter points stay well inside the four
    # source quadrants even with the existing preview's eight-dp inset.
    $renderHeight=[Math]::Min($height,$width/2)
    $renderWidth=$renderHeight*2
    $left=$x1+($width-$renderWidth)/2;$top=$y1+($height-$renderHeight)/2
    $actual=@()
    for($i=0;$i -lt 4;$i++) {
        $fx=0.75;if($i%2 -eq 0){$fx=0.25}
        $fy=0.75;if($i -lt 2){$fy=0.25}
        $x=[int]($left+$renderWidth*$fx)
        $y=[int]($top+$renderHeight*$fy)
        $pixel=$bitmap.GetPixel($x,$y)
        $color=@([int]$pixel.R,[int]$pixel.G,[int]$pixel.B);$actual+=,@($color)
        for($c=0;$c -lt 3;$c++){if([Math]::Abs($color[$c]-[int]$report.expected_quadrants[$i][$c]) -gt 12){throw 'Final release preview does not contain expected synthetic image pixels'}}
    }
    $report | Add-Member -NotePropertyName release_rendered_pixels_verified -NotePropertyValue $true -Force
    $report | Add-Member -NotePropertyName rendered_quadrants -NotePropertyValue $actual -Force
    $report | ConvertTo-Json -Depth 20 | Set-Content -LiteralPath $reportPath -Encoding utf8
    Write-Output 'PASS final release screenshot contains the four synthetic source quadrants'
} finally {$bitmap.Dispose()}
