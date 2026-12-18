"""Validate the Feishu template adapter using a sanitized fixture and optional local source files."""
import argparse
import copy
import json
import subprocess
import tempfile
import time
from pathlib import Path
from concurrent.futures import ThreadPoolExecutor
from urllib.request import Request, urlopen
from urllib.error import HTTPError, URLError

parser=argparse.ArgumentParser()
parser.add_argument('--source-dir',type=Path)
options=parser.parse_args()
root=Path(__file__).resolve().parents[1]
base='http://127.0.0.1:18766/mock'
fixture=json.loads((root/'examples/feishu_procurement.json').read_text(encoding='utf-8'))

def api(path,data=None):
    body=None if data is None else json.dumps(data).encode()
    with urlopen(Request(base+path,data=body,headers={'Content-Type':'application/json'}),timeout=10) as response:return json.load(response)

def reject(data):
    try:api('/feishu/procurement/preview',data)
    except HTTPError as error:
        assert error.code==400
        return
    raise AssertionError('Invalid Feishu payload accepted')

with tempfile.TemporaryDirectory(prefix='feishu-adapter-') as directory:
    temp=Path(directory)
    with (root/'target/verify-feishu.log').open('w',encoding='utf-8') as log:
        process=subprocess.Popen(['java','-Djdk.net.unixdomain.tmpdir='+str(temp),'-jar',str(root/'target/integration-0.1.0.jar'),'--server.port=18766'],cwd=temp,stdout=log,stderr=log)
        try:
            for _ in range(100):
                if process.poll() is not None:raise RuntimeError('Startup failed; see target/verify-feishu.log')
                try:
                    api('/sync/UNKNOWN')
                except HTTPError as error:
                    if error.code==404:break
                    raise
                except URLError:time.sleep(.1)
            normalized=api('/feishu/procurement/preview',fixture)
            assert normalized['fields']['expectedDeliveryDate']=='2026-12-19'
            assert len(normalized['fields']['items'])==2
            assert normalized['fields']['estimatedPrice']==800
            with ThreadPoolExecutor(max_workers=6) as pool:
                results=list(pool.map(lambda _:api('/feishu/procurement/sync',fixture),range(12)))
            number=results[0]['documentNo']
            assert all(result['syncStatus']=='SAVED' and result['documentNo']==number for result in results)
            document=api('/documents/'+number)
            assert document['source']['fields']['totalAmount']==800
            assert document['source']['fields']['items'][0]['calculatedAmount']==300
            assert document['source']['fields']['sourceApprovalFields']['items'][0]['submittedAmount']==1
            serialized=copy.deepcopy(fixture);serialized['form']=json.dumps(fixture['form'])
            assert api('/feishu/procurement/sync',serialized)['documentNo']==number
            changed=copy.deepcopy(fixture);changed['form'][0]['value']='Changed example'
            assert api('/feishu/procurement/sync',changed)['syncStatus']=='REVIEW_REQUIRED'
            rejected=copy.deepcopy(fixture);rejected.update(instance_code='DEMO-REJECTED',status='REJECTED')
            assert api('/feishu/procurement/sync',rejected)['syncStatus']=='SKIPPED'
            for invalid in [dict(fixture,form='invalid'),dict(fixture,form=fixture['form']+[fixture['form'][0]]),dict(fixture,status='PENDING')]:reject(invalid)
            missing=copy.deepcopy(fixture);missing.pop('user_id');reject(missing)
            assert api('/feishu/procurement/preview?applicantId=EXPLICIT_DEMO',missing)['applicantId']=='EXPLICIT_DEMO'
            print('PASS fixture array/string forms, control IDs, date conversion, separate submitted amount, concurrency, changes, rejections and validation')
            if options.source_dir:
                files=[options.source_dir/'收到数据.json',*sorted((options.source_dir/'approval-results').glob('*.json'))]
                for path in files:
                    original=json.loads(path.read_text(encoding='utf-8-sig'))
                    output=api('/feishu/procurement/preview?applicantId=EXPLICIT_LOCAL_REVIEW',original)
                    raw=original['form'];raw=json.loads(raw) if isinstance(raw,str) else raw
                    controls={item['id']:item['value'] for item in raw}
                    rows=controls['widget16510609006710001']
                    assert output['instanceId']==original['instance_code']
                    assert len(output['fields']['items'])==len(rows)
                    for normalized_row,original_row in zip(output['fields']['items'],rows):
                        cells={item['id']:item['value'] for item in original_row}
                        assert normalized_row['materialCode']==cells['widget17923823789520001']
                        assert normalized_row['quantity']==cells['widget16510609215120001']
                    assert output['fields']['expectedDeliveryDate']==controls['widget16510608918180001'][:10]
                print('PASS all '+str(len(files))+' supplied source JSON files parsed locally with original material codes and quantities preserved')
        finally:
            process.terminate();process.wait(timeout=15)
