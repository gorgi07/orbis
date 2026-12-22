#!/usr/bin/env python3
"""Execute real JMeter runs with a fresh, dedicated PostgreSQL per trial.
Requires JDK 21, Gradle, Docker Compose and JMeter on PATH. No Helios data touched.
"""
import argparse
import os
import shutil
import socket
import subprocess
import time
import urllib.request
from pathlib import Path
from datetime import datetime

ROOT = Path(__file__).resolve().parents[1]
JMETER = ROOT / 'jmeter'


def command(args, **kwargs):
    args = [str(a) for a in args]
    exe = shutil.which(args[0])
    if exe is None:
        raise RuntimeError(f'Missing executable: {args[0]}')
    args[0] = exe
    if os.name == 'nt' and exe.lower().endswith(('.bat', '.cmd')):
        args = ['cmd.exe', '/d', '/c', subprocess.list2cmdline(args)]
    return subprocess.run(args, cwd=ROOT, check=True, **kwargs)


def compose(*args):
    command(['docker', 'compose', '-p', 'orbis-lab2-tests', '-f', JMETER / 'compose.yaml', *args])


def check_port(port):
    with socket.socket() as sock:
        try:
            sock.bind(('127.0.0.1', port))
        except OSError as ex:
            raise RuntimeError(f'Port {port} is occupied; stop the other application first') from ex


def wait_ready(process, log_path, port):
    deadline = time.monotonic() + 120
    while time.monotonic() < deadline:
        if process.poll() is not None:
            raise RuntimeError(f'Orbis exited ({process.returncode}); inspect {log_path}')
        try:
            with urllib.request.urlopen(f'http://127.0.0.1:{port}/login', timeout=2) as response:
                if response.status == 200 and 'Orbis local demo accounts ready' in log_path.read_text(encoding='utf-8', errors='replace'):
                    return
        except (OSError, ValueError):
            pass
        time.sleep(1)
    raise RuntimeError(f'Orbis did not become ready: {log_path}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--threads', type=int, nargs='+', default=[2])
    parser.add_argument('--rounds', type=int, default=1)
    parser.add_argument('--levels', nargs='+', choices=['READ_COMMITTED','REPEATABLE_READ','SERIALIZABLE','READ_COMMITTED_LOCKED'], default=['READ_COMMITTED','REPEATABLE_READ','SERIALIZABLE'])
    parser.add_argument('--port', type=int, default=18081)
    parser.add_argument('--skip-build', action='store_true')
    args = parser.parse_args()
    if any(n < 2 or n > 100 for n in args.threads) or args.rounds < 1:
        parser.error('threads must be 2..100; rounds >= 1')
    if not 1024 <= args.port <= 65535 or args.port == 55432:
        parser.error('invalid application port')
    check_port(args.port)
    for exe in ('docker','java','jmeter') + (() if args.skip_build else ('gradle',)):
        if not shutil.which(exe):
            raise RuntimeError(f'{exe} not found on PATH')
    if not args.skip_build:
        command(['gradle','clean','test','bootJar'])
    jar = ROOT / 'build' / 'libs' / 'orbis.jar'
    if not jar.exists():
        raise RuntimeError('Build orbis.jar first')
    output = JMETER / 'results' / datetime.now().strftime('%Y%m%d-%H%M%S')
    output.mkdir(parents=True)
    print('Results:', output, flush=True)
    for level in args.levels:
        for threads in args.threads:
            for trial in range(1, args.rounds+1):
                run = output / f'{level}-{threads}t-{trial}'
                run.mkdir()
                # The project and container are exclusively for these tests.
                compose('down','--volumes','--remove-orphans')
                compose('up','-d','--wait')
                check_port(args.port)
                env = dict(os.environ, SPRING_PROFILES_ACTIVE='local',
                           DB_URL='jdbc:postgresql://127.0.0.1:55432/orbis_lab2_test', DB_USER='orbis_test',
                           DB_PASSWORD='orbis_test_only', DB_SCHEMA='public', PORT=str(args.port),
                           BIND_ADDRESS='127.0.0.1', ORBIS_ISOLATION=level, ORBIS_RETRIES='3', ORBIS_ADMIN_USERS='')
                log_path=run/'server.log'
                with log_path.open('wb') as log:
                    process = subprocess.Popen(['java','-jar',str(jar)],cwd=ROOT,env=env,stdout=log,stderr=subprocess.STDOUT)
                    try:
                        wait_ready(process,log_path,args.port)
                        command(['jmeter','-n','-t',JMETER/'orbis-concurrency.jmx', '-l',run/'results.jtl',
                                 '-j',run/'jmeter.log','-e','-o',run/'html',
                                 f'-JbaseUrl=http://127.0.0.1:{args.port}',f'-Jthreads={threads}',f'-JscriptDir={JMETER.as_posix()}',
                                 '-Jjmeter.save.saveservice.output_format=csv','-Jjmeter.save.saveservice.print_field_names=true',
                                 '-Jjmeter.save.saveservice.timestamp_format=ms'])
                    finally:
                        process.terminate()
                        try: process.wait(timeout=20)
                        except subprocess.TimeoutExpired: process.kill(); process.wait()
    command([os.sys.executable,JMETER/'summarize.py',output])
    print('Dedicated DB left running for inspection. Stop using docker compose -p orbis-lab2-tests -f jmeter/compose.yaml down.',flush=True)

if __name__ == '__main__':
    main()
