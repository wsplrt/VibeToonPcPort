"""Small regression tests for package-manifest validation; no third-party modules."""
import hashlib
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

CHECKER = Path(__file__).with_name('check_package_manifest.py')


class ManifestTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix='vibetoon manifest with spaces ')
        self.root = Path(self.temp.name)
        (self.root / 'licenses with spaces').mkdir()
        self.data = self.root / 'licenses with spaces' / 'NOTICE.txt'
        self.data.write_bytes(b'upstream notice\nsecond line\n')
        self.digest = hashlib.sha256(self.data.read_bytes()).hexdigest()
        self.manifest = self.root / 'SHA256SUMS.txt'
        self.write_manifest('licenses with spaces/NOTICE.txt')

    def tearDown(self):
        self.temp.cleanup()

    def write_manifest(self, path):
        self.manifest.write_text(f'{self.digest}  {path}\n', encoding='utf-8')

    def check(self, success, diagnostic=None):
        result = subprocess.run([sys.executable, str(CHECKER), str(self.root)], capture_output=True, text=True)
        self.assertEqual(result.returncode == 0, success, result.stdout + result.stderr)
        if diagnostic is not None:
            self.assertIn(diagnostic, result.stdout + result.stderr)

    def test_443_file_crlf_inventory_and_late_corruption(self):
        lines = [f'{self.digest}  licenses with spaces/NOTICE.txt']
        bulk = self.root / 'bulk'
        bulk.mkdir()
        for i in range(442):
            data = f'file-{i}'.encode()
            (bulk / f'{i:03}.txt').write_bytes(data)
            lines.append(f'{hashlib.sha256(data).hexdigest()}  bulk/{i:03}.txt')
        self.manifest.write_bytes(('\r\n'.join(lines) + '\r\n').encode())
        self.check(True, '443 files')
        (bulk / '441.txt').write_bytes(b'corrupt')
        self.check(False, 'SHA-256 mismatch')

    def test_manifest_input_limits(self):
        self.manifest.write_bytes(b'x' * (16 * 1024 * 1024 + 1))
        self.check(False, 'Manifest exceeds byte limit')
        self.write_manifest('a' * 4097)
        self.check(False, 'Unsafe or duplicate manifest path')
        with self.manifest.open('w', encoding='utf-8', newline='\n') as out:
            for i in range(100_001):
                out.write(f'{self.digest}  bulk/{i}.txt\n')
        self.check(False, 'Manifest entry limit exceeded')

    def test_shipped_runtime_notes_are_checked(self):
        notes = self.root / 'README-RUNTIME.txt'
        payload = Path(__file__).with_name(notes.name).read_bytes()
        notes.write_bytes(payload)
        with self.manifest.open('a', encoding='utf-8') as out:
            out.write(f'{hashlib.sha256(payload).hexdigest()}  {notes.name}\n')
        self.check(True, '2 files')
        notes.write_bytes(payload + b'\n')
        self.check(False, 'SHA-256 mismatch')

    def test_spaces_and_exact_bytes(self):
        self.check(True)
        self.data.write_bytes(b'upstream notice\r\nsecond line\r\n')
        self.check(False)

    def test_extra_and_missing(self):
        (self.root / 'unexpected').write_bytes(b'x')
        self.check(False)
        (self.root / 'unexpected').unlink()
        self.data.unlink()
        self.check(False)

    def test_traversal_and_duplicates(self):
        self.write_manifest('../NOTICE.txt')
        self.check(False)
        self.write_manifest('licenses with spaces/NOTICE.txt')
        with self.manifest.open('a', encoding='utf-8') as out:
            out.write(f'{self.digest}  licenses with spaces/NOTICE.txt\n')
        self.check(False)


    def test_noncanonical_and_windows_drive_paths(self):
        for name in ('licenses with spaces//NOTICE.txt', './licenses with spaces/NOTICE.txt',
                     'licenses with spaces/./NOTICE.txt', 'C:/NOTICE.txt', 'C:NOTICE.txt',
                     'licenses with spaces/NOTICE.txt.', 'licenses with spaces/NOTICE.txt ',
                     'SHA256SUMS.TXT', 'licenses with spaces/CON.txt', 'NUL', 'dir/LPT1.log',
                     'dir/bad?.txt', 'dir/bad|.txt', 'dir/COM1.ext', 'COM¹.txt',
                     'LPT².txt', 'NUL .txt', 'COM³.bin', 'CONIN$', 'CONOUT$.txt'):
            with self.subTest(path=name):
                self.write_manifest(name)
                self.check(False)

    def test_malformed_manifest_lines_and_utf8_are_rejected(self):
        for content in (b'broken\n', b'\xef\xbb\xbf' + self.digest.encode() + b'  item\n',
                        self.digest.encode() + b' item\n', self.digest.encode() + b'  bad\x00name\n',
                        self.digest.encode() + b'  bad\xffname\n'):
            with self.subTest(content=content):
                self.manifest.write_bytes(content)
                self.check(False)

    def test_unicode_casefold_duplicate_is_rejected_by_parser(self):
        self.manifest.write_text(f'{self.digest}  Straße.txt\n{self.digest}  STRASSE.txt\n', encoding='utf-8')
        self.check(False, 'Unsafe or duplicate manifest path')

    def test_empty_manifest_is_rejected(self):
        self.data.unlink()
        self.manifest.write_text('', encoding='utf-8')
        self.check(False)

    def test_root_symlink_is_rejected_when_supported(self):
        link = self.root.parent / (self.root.name + ' root link')
        try:
            link.symlink_to(self.root, target_is_directory=True)
        except (OSError, NotImplementedError):
            self.skipTest('Directory symlink creation requires permission')
        try:
            result = subprocess.run([sys.executable, str(CHECKER), str(link)], capture_output=True, text=True)
            self.assertNotEqual(0, result.returncode, result.stdout + result.stderr)
        finally:
            link.unlink()

    def test_casefold_duplicate_is_rejected(self):
        self.write_manifest('licenses with spaces/NOTICE.txt')
        with self.manifest.open('a', encoding='utf-8') as out:
            out.write(f'{self.digest}  licenses with spaces/notice.txt\n')
        self.check(False)

    def test_manifest_symlink_is_rejected_when_supported(self):
        target = self.root / 'actual-manifest.txt'
        self.manifest.rename(target)
        try:
            self.manifest.symlink_to(target)
        except (OSError, NotImplementedError):
            self.skipTest('Symlink creation requires filesystem support and permissions')
        self.check(False)

    @unittest.skipUnless(hasattr(os, 'mkfifo'), 'FIFOs unavailable on this platform')
    def test_manifest_fifo_is_rejected_without_blocking(self):
        self.manifest.unlink()
        try:
            os.mkfifo(self.manifest)
        except OSError:
            self.skipTest('Filesystem does not support FIFO creation')
        result = subprocess.run([sys.executable, str(CHECKER), str(self.root)],
                                capture_output=True, text=True, timeout=5)
        self.assertNotEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('Manifest must be a regular file', result.stderr)

    @unittest.skipUnless(hasattr(os, 'mkfifo'), 'FIFOs unavailable on this platform')
    def test_non_regular_file_is_rejected(self):
        fifo = self.root / 'unexpected-fifo'
        try:
            os.mkfifo(fifo)
        except OSError:
            self.skipTest('Filesystem does not support FIFO creation')
        self.check(False)

    def test_links_are_rejected_when_supported(self):
        link = self.root / 'linked.txt'
        try:
            link.symlink_to(self.data)
        except (OSError, NotImplementedError):
            self.skipTest('Symlink creation requires filesystem support and permissions')
        self.check(False)
        link.unlink()
        self.check(True)
        directory_link = self.root / 'linked directory'
        try:
            directory_link.symlink_to(self.data.parent, target_is_directory=True)
        except (OSError, NotImplementedError):
            self.skipTest('Directory symlink creation requires permission')
        self.check(False)
        directory_link.unlink()
        self.check(True)


if __name__ == '__main__':
    unittest.main()
