"""Stage pinned private Step 56 validation inputs locally. No network or app assets."""
import argparse
import hashlib
import io
from pathlib import Path
from zipfile import ZipFile

SHA = '5509917235576da847c5e6dc9343762f6fab444d0fab0e1a1275853262aca895'
output = Path(__file__).resolve().parents[1] / 'app/src/androidTest/assets/step56'
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('archive', type=Path)
archive = parser.parse_args().archive
digest = hashlib.sha256()
with archive.open('rb') as stream:
    for chunk in iter(lambda: stream.read(1024 * 1024), b''):
        digest.update(chunk)
if digest.hexdigest() != SHA:
    raise SystemExit('Unexpected Step 56 archive SHA-256')
output.mkdir(exist_ok=True, parents=True)
with ZipFile(archive) as package:
    for name in ['model/fixture.rgb', 'model/fixture.jsonl', 'logs/scan.json', 'transitions/registry.json']:
        (output / Path(name).name).write_bytes(package.read('recovery/' + name))
    with ZipFile(io.BytesIO(package.read('ref.zip'))) as reference:
        for name in ['LifeGuard/lifeguard_v1_candidate/lifeguard_test_vectors.json',
                     'LifeGuard/lifeguard_v1_candidate/lifeguard_temporal_test_vectors.json',
                     'DamageGuard/damageguard_v1_candidate/damageguard_test_vectors.json',
                     *('EditNet/run_20261213T200143Z_b98ed823/' + name for name in
                       ('presentation.csv', 'life_support.json', 'context.json', 'editnet.edl.json', 'baseline.edl.json'))]:
            data = reference.read('ghost_engine_v1/02_algorithms/reference/' + name)
            (output / Path(name).name).write_bytes(data)
print('Staged private qualification inputs in', output)
