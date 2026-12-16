"""Validate CycloneDX inventories and require evidence that Trivy read each ecosystem."""
import hashlib
import json
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
TYPES = {'backend': 'jar', 'frontend': 'node-pkg', 'postgres': 'alpine'}


def write(path, data):
    path.write_text(json.dumps(data, indent=2, ensure_ascii=False) + '\n', encoding='utf-8')


def inventory(path, app):
    bom = json.loads(path.read_bytes())
    if bom.get('bomFormat') != 'CycloneDX' or not bom.get('specVersion') or not bom.get('components'):
        raise ValueError(f'{app}: missing CycloneDX inventory')
    root = bom['metadata']['component']
    components = {(c['name'], c.get('version')) for c in bom['components']}
    names = {name for name, version in components if version}
    if app == 'backend':
        pom = ET.parse(ROOT / 'backend/pom.xml')
        required = {'postgresql', 'flyway-core', 'pdfbox', 'spring-boot', 'spring-boot-starter-webmvc',
                    'spring-boot-starter-flyway', 'spring-security-web', 'spring-webmvc', 'tomcat-embed-core'}
        tomcat = pom.findtext('./{*}properties/{*}tomcat.version')
        if (root['name'] != pom.findtext('./{*}artifactId') or root['version'] != pom.findtext('./{*}version')
                or ('spring-boot', pom.findtext('./{*}parent/{*}version')) not in components
                or any(version != tomcat for name, version in components if name.startswith('tomcat-embed-'))
                or not required <= names or 'spring-boot-starter-test' in names):
            raise ValueError('Unexpected Maven dependency set')
    elif app == 'frontend':
        pkg = json.loads((ROOT / 'frontend/package.json').read_bytes())
        expected = set(pkg['dependencies'].items()) | set(pkg['devDependencies'].items())
        if root['purl'] != f"pkg:npm/{pkg['name']}@{pkg['version']}" or not expected <= components:
            raise ValueError('Unexpected npm dependency set')
    else:
        # A local Docker build can lack a registry digest and therefore a purl.
        image_id = (path.parent / 'postgres-id.txt').read_text().strip()
        scanned_ids = [p['value'] for p in root.get('properties', [])
                       if p['name'] == 'aquasecurity:trivy:ImageID']
        if (root['type'] != 'container' or not {'alpine', 'musl'} <= names
                or not re.fullmatch(r'sha256:[a-f0-9]{64}', image_id) or scanned_ids != [image_id]
                or ('purl' in root and '@sha256:' not in root['purl'])):
            raise ValueError('Expected the local Alpine image with a matching Docker image ID')
    return bom


def prepare(folder):
    for app in TYPES:
        path = folder / f'{app}.cdx.json'
        bom = inventory(path, app)
        root = bom['metadata']['component']
        if app == 'backend':
            # Spring Boot parent metadata is not the project's license or website.
            for field in ('licenses', 'description', 'externalReferences'):
                root.pop(field, None)
            root['type'] = 'application'
        elif app == 'frontend':
            root['name'] = json.loads((ROOT / 'frontend/package.json').read_bytes())['name']
        else:
            version = (folder / 'postgres-version.txt').read_text().strip()
            if not re.fullmatch(r'postgres \(PostgreSQL\) 17\.\d+.*', version):
                raise ValueError('Unexpected PostgreSQL version')
            root.setdefault('properties', []).append({'name': 'recovery:server-version', 'value': version})
        write(path, bom)


def summarize(folder):
    report = {}
    for app, kind in TYPES.items():
        path = folder / f'{app}.cdx.json'
        bom = inventory(path, app)
        scan = json.loads((folder / f'{app}.scan.json').read_bytes())
        if (scan.get('ArtifactType') != 'cyclonedx' or Path(scan['ArtifactName']).name != path.name
                or not any(r['Type'] == kind for r in scan['Results'])):
            raise ValueError(f'{app}: missing {kind} scan')
        severities = [v['Severity'] for r in scan['Results'] for v in r.get('Vulnerabilities', [])]
        report[app] = dict(components=len(bom['components']), high=severities.count('HIGH'),
                           critical=severities.count('CRITICAL'), scanned=scan['CreatedAt'],
                           trivy=scan['Trivy']['Version'], sha256=hashlib.sha256(path.read_bytes()).hexdigest())
        print(app, report[app])
    write(folder / 'summary.json', report)


def gate(folder):
    report = json.loads((folder / 'summary.json').read_bytes())
    if any(report[app]['critical'] for app in TYPES):
        raise SystemExit('CRITICAL findings require review before release')


if __name__ == '__main__':
    {'prepare': prepare, 'summarize': summarize, 'gate': gate}[sys.argv[1]](Path(sys.argv[2]))
