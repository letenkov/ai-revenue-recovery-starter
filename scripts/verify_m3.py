#!/usr/bin/env python3
"""Run the complete synthetic regression and publish only verified M3 measurements."""
import hashlib
import json
import math
from pathlib import Path
import subprocess
import tempfile
import sys

ROOT = Path(__file__).resolve().parents[1]


def digest(path):
    return hashlib.sha256((ROOT / path).read_bytes()).hexdigest()


def rate(successes, total):
    if not total:
        return None
    # Wilson score interval. Descriptive only for these correlated synthetic examples.
    z = 1.959963984540054
    p = successes / total
    scale = 1 + z*z/total
    center = (p + z*z/(2*total)) / scale
    radius = z * math.sqrt((p*(1-p) + z*z/(4*total)) / total) / scale
    return dict(passed=successes, total=total, percent=round(100*p, 2),
                wilson95=[round(100*max(0, center-radius), 2), round(100*min(1, center+radius), 2)])


def distribution(values, divisor=1):
    ordered = sorted(values)
    if not ordered:
        return None
    return {'n': len(values), **{
        f'p{q}': round(ordered[math.ceil(q*len(values)/100)-1] / divisor, 3) for q in (50, 95)}}


def summarize(data):
    expected, found = set(data['expected']), set(data['found'])
    tp = len(expected & found)
    # Strict regression for the current corpus, independent of proposed pilot thresholds.
    if (data['manifestHash'] != digest('fixtures/manifest.json')
            or data['investigationPrompt'] != digest('prompts/investigate.md')
            or data['extractionModel'] != 'fixture-v1' or data['investigationModel'] != 'fixture-investigation-v1'
            or data['outOfScope'] != 'DENIED'
            or data['rejectedChanges'] != ['amount', 'action', 'duplicate', 'foreign', 'missing']
            or data['examples'] != ['E01', 'E02', 'E03', 'E04', 'E05', 'E06']
            or (data['golden'], data['exact'], data['spans'], data['abstentions'], data['references'])
            != (8, 7, 42, 9, 9)
            or expected != found or tp != 2 or len(data['extractionNs']) != 8
            or len(data['units']) != tp or len(data['investigationNs']) != tp
            or not all(0 < n <= 12000 for n in data['units'])
            or not all(0 < n < 60_000_000_000 for n in data['investigationNs'])):
        raise ValueError('Incomplete or inconsistent M3 evaluation')
    return dict(
        scope='synthetic-mock', extractionPrompt=digest('prompts/extract-contract.md'),
        measurements=data, exact=rate(data['exact'], 7), evidence=rate(data['spans'], 42),
        abstention=rate(data['abstentions'], 9), golden=rate(data['golden'], 8),
        references=rate(data['references'], 9), precision=rate(tp, len(found)),
        recall=rate(tp, len(expected)), extractionMs=distribution(data['extractionNs'], 1_000_000),
        investigationMs=distribution(data['investigationNs'], 1_000_000),
        mockUnits=distribution(data['units']), providerCostRub=distribution([0]*tp))


def main():
    subprocess.run([sys.executable, 'scripts/test_verify_m3.py'], cwd=ROOT, check=True)
    records = []
    with subprocess.Popen(['./scripts/verify_m2.sh'], cwd=ROOT, stdout=subprocess.PIPE,
                          text=True, encoding='utf-8') as process:
        for line in process.stdout:
            print(line, end='', flush=True)
            if line.startswith('M3_EVAL '):
                records.append(line.partition(' ')[2])
    if process.returncode:
        raise SystemExit(process.returncode)
    if len(records) != 1:
        raise SystemExit('Expected exactly one M3_EVAL record')
    result = summarize(json.loads(records[0]))
    output = ROOT / '.rr-local'
    output.mkdir(exist_ok=True)
    with tempfile.NamedTemporaryFile(mode='w', dir=output, encoding='utf-8', delete=False) as report:
        json.dump(result, report, indent=2)
        report.write('\n')
    Path(report.name).replace(output / 'm3-evaluation.json')
    print('PASS: M3 synthetic acceptance, .rr-local/m3-evaluation.json')


if __name__ == '__main__':
    main()
