#!/usr/bin/env python3
"""Replay A → B → A on a named, disposable Android 16 AVD with an empty visit database."""
import argparse
import json
import os
import re
import shlex
import subprocess
import time

HOST = 'org.agentos.environment.arrival'
TIMELINE = 'org.agentos.assistant.activity-history'
KEY = 'location_background_throttle_package_whitelist'


def verify(adb, serial, name):
    def device(*args):
        return subprocess.check_output([adb, '-s', serial, *args], text=True, timeout=40).strip()

    def shell(*args):
        return device('shell', shlex.join(args))

    def request(method, data, authority=HOST):
        raw = shell('content', 'call', '--uri', 'content://' + authority,
                    '--method', method, '--arg', json.dumps(data, separators=(',', ':')))
        return json.JSONDecoder().raw_decode(raw.split('result=', 1)[1])[0]

    def visits(action, **data):
        answer = request('visits/' + action, data)
        assert answer.get('ok'), answer.get('code')
        return answer['result']

    def timeline():
        method, data = 'list', {'types': ['visit'], 'preset': 'last_7_days'}
        for _ in range(100):
            reply = request(method, data, TIMELINE)
            assert reply.get('ok'), reply.get('code')
            page = reply['result']
            if not page.get('pending'):
                return page
            method, data = 'operation/status', {'operationId': page['operationId']}
            time.sleep(0.2)
        raise TimeoutError('timeline')

    if (not re.fullmatch('emulator-[0-9]+', serial) or shell('getprop', 'ro.kernel.qemu') != '1'
            or not name or shell('getprop', 'ro.boot.qemu.avd_name') != name):
        raise SystemExit('Use the exact isolated emulator serial and AVD name')
    status = visits('status')
    if status['enabled'] or status['lookup'] or not status['available'] or status['days'] != 30:
        raise SystemExit('Requires a fresh disabled host with precise background permission')
    assert request('visits/list', {})['code'] == 'HISTORY_DISABLED'
    previous = shell('settings', 'get', 'global', KEY)
    ids = set()
    try:
        shell('settings', 'put', 'global', KEY, HOST)
        visits('configure', enabled=True)
        assert visits('list')['total'] == 0, 'Existing visits, aborting'
        for index, (lon, lat) in enumerate([('-122.3932', '37.7931'), ('-122.4132', '37.8131'),
                                            ('-122.3932', '37.7931')], 1):
            deadline = time.monotonic() + 650
            while time.monotonic() < deadline:
                device('emu', 'geo', 'fix', lon, lat)
                time.sleep(10)
                stops = visits('list')['items']
                if len(stops) == index and stops[0]['state'] == 'active':
                    break
            else:
                raise TimeoutError('stop ' + str(index))
            assert stops[0]['durationMs'] >= 300000
            assert not {'lat', 'lon', 'latitude', 'longitude'}.intersection(stops[0])
            ids.add(stops[0]['id'])
            print('Confirmed stop', index, flush=True)
            # Allow at least one more stationary sample before moving.
            for _ in range(13):
                device('emu', 'geo', 'fix', lon, lat)
                time.sleep(10)
        assert len(ids) == 3
        assert stops[0]['placeId'] == stops[2]['placeId'] != stops[1]['placeId']
        assert stops[0]['endMs'] is None and all(s['state'] == 'complete' for s in stops[1:])
        visits('rename', placeId=stops[0]['placeId'], label='Pier')
        assert visits('list', query='pier', limit=1)['nextOffset'] == 1
        events = visits('events')['items']
        assert len({e['eventId'] for e in events}) == 5
        assert sorted(e['kind'] for e in events) == ['arrived'] * 3 + ['left'] * 2
        assert {row['resourceId'] for row in timeline()['items']} == ids
        assert request('visits/delete', {'all': True})['code'] == 'INVALID_ARGUMENT'
        visits('delete', id=stops[1]['id'], confirm=True)
        assert stops[1]['id'] not in {row['resourceId'] for row in timeline()['items']}
        visits('configure', enabled=False)
        assert timeline()['partial']
        print('PASS revisits, event boundaries, naming, timeline, deletion, pause')
    finally:
        try:
            visits('configure', enabled=False)
            for visit_id in ids:
                visits('delete', id=visit_id, confirm=True)
        finally:
            if previous == 'null':
                shell('settings', 'delete', 'global', KEY)
            else:
                shell('settings', 'put', 'global', KEY, previous)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('serial')
    parser.add_argument('avd')
    parser.add_argument('--adb', default=os.environ.get('ADB', 'adb'))
    args = parser.parse_args()
    verify(args.adb, args.serial, args.avd)
