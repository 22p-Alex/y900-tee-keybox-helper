#!/usr/bin/env python3
"""Deploy only the committed source/configuration, to the verified tablet."""
import argparse
import hashlib
import pathlib
import shlex
import subprocess

ROOT = pathlib.Path(__file__).resolve().parent
parser = argparse.ArgumentParser()
parser.add_argument('--adb',default='/Users/22p/Documents/ChatGPT/Andriod-pen/.tools/platform-tools/adb')
parser.add_argument('--serial',default='10.214.246.107:33741')
parser.add_argument('--upgrade',action='store_true',help='Upgrade only this helper; keep its existing watcher and original TEE processes running')
args = parser.parse_args()

def git(*argv):
    return subprocess.check_output(['git','-C',str(ROOT),*argv])

if git('status','--porcelain','--untracked-files=all').strip():
    raise SystemExit('Refusing deployment: source/configuration has uncommitted changes')
commit = git('rev-parse','HEAD').decode().strip()
dex = ROOT/'build'/'dex'/'classes.dex'
if not dex.is_file(): raise SystemExit('Run sh build.sh first')
expected_source = hashlib.sha256(git('show','HEAD:src/local/teehelper/Updater.java')).hexdigest()
if (ROOT/'build'/'source-sha256.txt').read_text().strip() != expected_source:
    raise SystemExit('Refusing deployment: DEX was built from a different source version')
if (ROOT/'build'/'dex-sha256.txt').read_text().strip() != hashlib.sha256(dex.read_bytes()).hexdigest():
    raise SystemExit('Refusing deployment: DEX digest differs from the build manifest')
package = ROOT/'build'/'deploy'
package.mkdir(parents=True,exist_ok=True)
files = git('ls-tree','-r','--name-only','HEAD','module').decode().splitlines()
for path in files:
    relative = pathlib.Path(path).relative_to('module')
    (package/relative).parent.mkdir(parents=True,exist_ok=True)
    (package/relative).write_bytes(git('show','HEAD:'+path))
(package/'classes.dex').write_bytes(dex.read_bytes())
(package/'source-commit.txt').write_text(commit+'\n')
adb = [args.adb,'-s',args.serial]

def run(*argv,**kwargs): return subprocess.run([*adb,*argv],check=True,**kwargs)
def shell(script): return subprocess.check_output([*adb,'shell',"su -c 'sh -s'"],input=script.encode()).decode()

identity = subprocess.check_output([*adb,'shell','getprop','ro.serialno']).decode().strip()
if identity != 'HA2Q67G1': raise SystemExit('Refusing deployment: wrong tablet identity')
target='/data/adb/modules/teesim_keybox_helper'
stage='/data/local/tmp/teehelper-stage-'+commit[:12]
run('shell','mkdir','-p',stage)
upload_files = [package/pathlib.Path(path).relative_to('module') for path in files]
upload_files += [package/'classes.dex',package/'source-commit.txt']
for file in upload_files:
    remote = stage+'/'+file.relative_to(package).as_posix()
    run('shell','mkdir','-p',str(pathlib.PurePosixPath(remote).parent))
    run('push',str(file),remote,stdout=subprocess.DEVNULL)
script='set -eu\n'
if args.upgrade:
    script+='test -d '+shlex.quote(target)+'\n'
    script+='test ! -e '+shlex.quote(target+'/disable')+'\n'
    script+='test ! -e '+shlex.quote(target+'/remove')+'\n'
    script+='test "$(sed -n "s/^id=//p" '+shlex.quote(target+'/module.prop')+')" = teesim_keybox_helper\n'
else:
    script+='test ! -e '+shlex.quote(target)+'\n'
script+='chown -R 0:0 '+shlex.quote(stage)+'\n'
script+='find '+shlex.quote(stage)+' -type d -exec chmod 0755 {} \\;\n'
for file in upload_files:
    path=stage+'/'+file.relative_to(package).as_posix()
    script+='chmod '+('0755' if file.suffix=='.sh' else '0600')+' '+shlex.quote(path)+'\n'
    digest=hashlib.sha256(file.read_bytes()).hexdigest()
    script+='test "$(sha256sum '+shlex.quote(path)+' | cut -d " " -f 1)" = '+shlex.quote(digest)+'\n'
script+=shlex.quote(stage+'/run.sh')+' validate-active\n'
if args.upgrade:
    script+='mkdir -p /data/adb/teesim-keybox-helper/module-backups\n'
    script+='chmod 0700 /data/adb/teesim-keybox-helper/module-backups\n'
    script+='PREVIOUS=$(mktemp -d /data/adb/teesim-keybox-helper/module-backups/upgrade.XXXXXXXXXXXX)\n'
    script+='mv '+shlex.quote(target)+' "$PREVIOUS/module"\n'
    script+="trap 'if [ ! -d "+target+" ]; then mv \"$PREVIOUS/module\" "+target+"; fi' EXIT\n"
script+='mv '+shlex.quote(stage)+' '+shlex.quote(target)+'\n'
script+=shlex.quote(target+'/run.sh')+(' ui-status\n' if args.upgrade else ' check\n')
if not args.upgrade:
    script+='nohup sh '+shlex.quote(target+'/service.sh')+' >/data/adb/teesim-keybox-helper/service.log 2>&1 </dev/null &\n'
script+='printf "Installed committed helper '+commit+'\\n"\n'
print(shell(script))
