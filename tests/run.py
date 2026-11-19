#!/usr/bin/env python3
"""Generated test credentials stay in ignored build/; none are committed."""
import http.server
import json
import pathlib
import os
import subprocess
import threading
import urllib.request
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parents[1]
OUT = ROOT / 'build' / 'fixtures'
OUT.mkdir(parents=True, exist_ok=True)
OPENSSL = '/opt/homebrew/bin/openssl'

def openssl(*args):
    subprocess.run([OPENSSL, *map(str, args)], cwd=OUT, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

def ec(name):
    openssl('ecparam', '-name', 'prime256v1', '-genkey', '-noout', '-out', name+'.key')

ec('root'); ec('intermediate'); ec('old'); ec('new'); ec('other')
openssl('req', '-new', '-x509', '-key', 'root.key', '-subj', '/CN=Test EC Root', '-days', '365', '-out', 'root.pem', '-addext', 'basicConstraints=critical,CA:TRUE', '-addext', 'keyUsage=critical,keyCertSign,cRLSign')
(OUT/'ca.ext').write_text('basicConstraints=critical,CA:TRUE\nkeyUsage=critical,keyCertSign,cRLSign,digitalSignature\n')
for name, issuer, days in [('intermediate','root',100),('old','intermediate',1),('new','intermediate',10)]:
    openssl('req','-new','-key',name+'.key','-subj','/CN=Test '+name,'-out',name+'.csr')
    openssl('x509','-req','-in',name+'.csr','-CA',issuer+'.pem','-CAkey',issuer+'.key','-CAcreateserial','-days',days,'-out',name+'.pem','-extfile','ca.ext')
openssl('genrsa','-traditional','-out','rsa.key',2048)
openssl('req','-new','-x509','-key','rsa.key','-subj','/CN=Test RSA Root','-days',365,'-out','rsa.pem','-addext','basicConstraints=critical,CA:TRUE','-addext','keyUsage=critical,keyCertSign,cRLSign,digitalSignature')
openssl('req','-new','-key','rsa.key','-subj','/CN=Test RSA Leaf','-out','rsa-leaf.csr')
openssl('x509','-req','-in','rsa-leaf.csr','-CA','rsa.pem','-CAkey','rsa.key','-CAcreateserial','-days',365,'-out','rsa-leaf.pem','-extfile','ca.ext')

def make(name, rsa=False, private=None, bad_chain=False):
    root=ET.Element('AndroidAttestation');ET.SubElement(root,'NumberOfKeyboxes').text='1';box=ET.SubElement(root,'Keybox',DeviceID='test')
    def key(algorithm, pk, certs):
        k=ET.SubElement(box,'Key',algorithm=algorithm);ET.SubElement(k,'PrivateKey',format='pem').text=(OUT/pk).read_text()
        c=ET.SubElement(k,'CertificateChain');ET.SubElement(c,'NumberOfCertificates').text=str(len(certs))
        for cert in certs:ET.SubElement(c,'Certificate',format='pem').text=(OUT/cert).read_text()
    key('ecdsa',(private or name)+'.key',[name+'.pem',('old.pem' if bad_chain else 'intermediate.pem'),'root.pem'])
    if rsa:key('rsa','rsa.key',['rsa-leaf.pem','rsa.pem'])
    return ET.tostring(root,encoding='utf-8',xml_declaration=True)
(OUT/'old.xml').write_bytes(make('old',rsa=True));(OUT/'new.xml').write_bytes(make('new'))
(OUT/'mismatch.xml').write_bytes(make('new',private='other'));(OUT/'bad-chain.xml').write_bytes(make('new',bad_chain=True))

class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path.endswith('/unavailable'):
            self.send_response(503);self.end_headers();return
        body=json.dumps({'entries':{}}).encode();self.send_response(200);self.end_headers();self.wfile.write(body)
    def log_message(self,*args):pass

server=http.server.HTTPServer(('127.0.0.1',0),Handler)
threading.Thread(target=server.serve_forever,daemon=True).start()
classes=ROOT/'build'/'host-tests';classes.mkdir(exist_ok=True)
jsonjar=pathlib.Path(os.environ.get('TEE_JSON_JAR',ROOT/'build'/'deps'/'json-20240303.jar'))
if not jsonjar.exists():
    jsonjar.parent.mkdir(parents=True,exist_ok=True)
    urllib.request.urlretrieve('https://repo.maven.apache.org/maven2/org/json/json/20240303/json-20240303.jar',jsonjar)
subprocess.run(['javac','-encoding','UTF-8','-cp',str(jsonjar),'-d',str(classes),str(ROOT/'src/local/teehelper/Updater.java'),str(ROOT/'tests/IntegrationTest.java')],check=True)
try:subprocess.run(['java','-cp',str(classes)+':'+str(jsonjar),'local.teehelper.IntegrationTest',str(OUT),'http://127.0.0.1:'+str(server.server_port)+'/crl'],check=True)
finally:server.shutdown()
