#!/usr/bin/env python3
"""Aggregate measured JMeter results; never synthesizes timings or outcomes."""
import csv
import math
import re
import statistics
import sys
from collections import Counter, defaultdict
from pathlib import Path


def percentile(numbers,p):
    return sorted(numbers)[max(0, math.ceil(len(numbers)*p)-1)]


def main(root):
    root=Path(root)
    summary=[]
    runs=[]
    for file in sorted(root.rglob('results.jtl')):
        run=file.parent.name
        match=re.fullmatch(r'(READ_COMMITTED_LOCKED|READ_COMMITTED|REPEATABLE_READ|SERIALIZABLE)-(\d+)t-(\d+)',run)
        if not match: continue
        with file.open(encoding='utf-8-sig', newline='') as f:
            rows=list(csv.DictReader(f))
        groups=defaultdict(list)
        for r in rows:
            if ' / ' in r['label']:
                groups[r['label'].split(' / ')[0]].append(r)
        server=(file.parent/'server.log').read_text(encoding='utf-8',errors='replace') if (file.parent/'server.log').exists() else ''
        runs.append(dict(isolation=match[1],threads=int(match[2]),trial=int(match[3]),
                         tx_conflicts=server.count('ORBIS_TX_CONFLICT'), exhausted_retries=server.count('exhausted=true'),
                         failed_samples=sum(r.get('success')!='true' for r in rows)))
        for case, samples in sorted(groups.items()):
            actions=[r for r in samples if r['label'].endswith(' / action')]
            verify=[r for r in samples if r['label'].endswith(' / verify')]
            prep=[r for r in samples if r['label'].endswith(' / prepare')]
            if not actions: continue
            times=[int(r['elapsed']) for r in actions]
            start=min(int(r['timeStamp']) for r in actions)
            end=max(int(r['timeStamp'])+int(r['elapsed']) for r in actions)
            codes=Counter(r['responseCode'] for r in actions)
            expected=2 if case=="reassign_locations" else int(match[2]); failed=sum(r.get('success')!='true' for r in verify+prep+actions)
            summary.append(dict(isolation=match[1],threads=int(match[2]),scenario_threads=expected,trial=int(match[3]),scenario=case,
                requests=len(actions),http_codes=';'.join(f'{k}:{v}' for k,v in sorted(codes.items())),
                mean_ms=round(statistics.mean(times),2),p95_ms=percentile(times,.95),p99_ms=percentile(times,.99),
                throughput_per_sec=round(len(actions)*1000/max(1,end-start),2),
                failed_checks=failed,pass_invariant=(len(actions)==len(verify)==len(prep)==expected and failed==0)))
    for name,data in [('scenario-summary.csv',summary),('run-summary.csv',runs)]:
        if data:
            with (root/name).open('w',encoding='utf-8-sig',newline='') as f:
                writer=csv.DictWriter(f,fieldnames=list(data[0]));writer.writeheader();writer.writerows(data)
    if not summary:
        raise SystemExit('No actual JTL data found. Run JMeter first.')
    print(f'{len(summary)} scenario results, {sum(not r["pass_invariant"] for r in summary)} failed invariants/checks. See {root / "scenario-summary.csv"}')

if __name__=='__main__':
    if len(sys.argv)!=2: raise SystemExit('Usage: python jmeter/summarize.py jmeter/results/<run>')
    main(sys.argv[1])
