from pathlib import Path
import tempfile
import unittest
import xml.etree.ElementTree as ET

from report import ROOT, check_gosu_scan, gate, inventory, record_gosu_version, TYPES, write


class InventoryTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.folder = Path(tmp.name)

    def test_empty_inventory(self):
        path = self.folder / 'empty.json'
        write(path, {'bomFormat': 'CycloneDX', 'specVersion': '1.6', 'components': []})
        with self.assertRaises(ValueError):
            inventory(path, 'backend')

    def test_missing_dependencies(self):
        path = self.folder / 'partial.json'
        write(path, dict(bomFormat='CycloneDX', specVersion='1.5', components=[dict(name='react', version='1')],
                         metadata=dict(component=dict(purl='pkg:npm/recovery-ui@0.1.0'))))
        with self.assertRaises(ValueError):
            inventory(path, 'frontend')

    def test_backend_inventory(self):
        pom = ET.parse(ROOT / 'backend/pom.xml')
        path = self.folder / 'backend.json'
        root = dict(name=pom.findtext('./{*}artifactId'), version=pom.findtext('./{*}version'))
        versions = {name: '1' for name in ('postgresql', 'flyway-core', 'pdfbox', 'spring-boot-starter-webmvc',
                                           'spring-boot-starter-flyway', 'spring-security-web', 'spring-webmvc')}
        versions['spring-boot'] = pom.findtext('./{*}parent/{*}version')
        versions['tomcat-embed-core'] = versions['tomcat-embed-el'] = pom.findtext('./{*}properties/{*}tomcat.version')

        def check(deps):
            write(path, dict(bomFormat='CycloneDX', specVersion='1.6', metadata=dict(component=root),
                             components=[dict(name=k, version=v) for k, v in deps.items()]))
            inventory(path, 'backend')

        check(versions)
        with self.assertRaises(ValueError):
            check({**versions, 'tomcat-embed-el': '0.0.0'})
        with self.assertRaises(ValueError):
            check({k: v for k, v in versions.items() if k != 'spring-security-web'})

    def test_local_image_without_registry_purl(self):
        path = self.folder / 'postgres.cdx.json'
        image_id = 'sha256:' + 'a' * 64
        expected = self.folder / 'postgres-id.txt'
        expected.write_text(image_id)
        root = dict(type='container', properties=[dict(name='aquasecurity:trivy:ImageID', value=image_id)])
        write(path, dict(bomFormat='CycloneDX', specVersion='1.6', metadata=dict(component=root),
                         components=[dict(name=k, version='1') for k in ('alpine', 'musl')]))
        inventory(path, 'postgres')
        expected.write_text('sha256:' + 'b' * 64)
        with self.assertRaises(ValueError):
            inventory(path, 'postgres')

    def test_archive_version_requires_matching_toolchain(self):
        gosu = {'name': 'github.com/tianon/gosu', 'bom-ref': 'original'}
        components = [gosu, dict(name='stdlib', version='v1.27.5')]
        record_gosu_version(components, '1.20 (go1.27.5 on linux/amd64; gc)')
        self.assertEqual(gosu['purl'], 'pkg:golang/github.com/tianon/gosu@v1.20.0')
        self.assertEqual(gosu['bom-ref'], 'original')
        with self.assertRaises(ValueError):
            record_gosu_version(components, '1.20 (go1.24.6 on linux/amd64; gc)')
        with self.assertRaises(ValueError):
            record_gosu_version(components, '1.21 (go1.27.5 on linux/amd64; gc)')

    def test_gosu_scan_coverage(self):
        check_gosu_scan([dict(Type='gobinary', Target='usr/local/bin/gosu')])
        for result in (dict(Type='alpine', Target='usr/local/bin/gosu'),
                       dict(Type='gobinary', Target='usr/local/bin/other')):
            with self.subTest(result=result), self.assertRaises(ValueError):
                check_gosu_scan([result])

    def test_release_gate(self):
        path = self.folder / 'summary.json'
        counts = {app: dict(critical=0) for app in TYPES}
        write(path, counts)
        gate(self.folder)
        for app in TYPES:
            with self.subTest(app=app), self.assertRaises(SystemExit):
                write(path, {**counts, app: dict(critical=1)})
                gate(self.folder)


if __name__ == '__main__':
    unittest.main()
