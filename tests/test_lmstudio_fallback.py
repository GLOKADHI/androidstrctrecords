import io
import json
import urllib.error

import pytest
from PIL import Image

from core.lmstudio_validator import LMStudioValidator


def picture(color='red'):
    buffer = io.BytesIO()
    Image.new('RGB', (64, 64), color).save(buffer, format='PNG')
    return buffer.getvalue()


def verdict(score=0, submission_id='sub1'):
    return dict(submission_id=submission_id, score=score, category_match=False, description_match=False,
                evidence_match=False, evidence_quality='INSUFFICIENT', reason='Solid color is not study proof.', warnings=[])


class Reply(io.BytesIO):
    pass


class FakeLocalServer:
    def __init__(self, output=None):
        self.requests = []
        self.output = output or verdict()

    def open(self, request, timeout):
        self.requests.append(request)
        data = {'data': [{'id': 'google/gemma-4-e4b'}]} if request.data is None else {
            'choices': [{'message': {'content': json.dumps(self.output)}}]}
        return Reply(json.dumps(data).encode())


def test_all_original_images_go_to_loopback_with_strict_score_schema(monkeypatch):
    monkeypatch.setenv('STRICTRECORDS_LM_STUDIO_ENABLED', '1')
    server = FakeLocalServer()
    images = [picture('red'), picture('blue')]
    result = LMStudioValidator(server).validate_evidence('sub1', 'STUDY', 'Read calculus notes for an hour', images)
    assert result.score == 0 and result.validation_provider == 'LM_STUDIO_FALLBACK'
    payload = json.loads(server.requests[-1].data)
    assert payload['response_format']['type'] == 'json_schema'
    attachments = payload['messages'][0]['content'][1:]
    import base64
    assert [base64.b64decode(x['image_url']['url'].split(',', 1)[1]) for x in attachments] == images
    assert all(r.full_url.startswith('http://127.0.0.1:1234/v1/') for r in server.requests)
    assert all(r.get_header('Authorization') is None for r in server.requests)


@pytest.mark.parametrize('output', [verdict(9), verdict(True), verdict(submission_id='other'), {'score': 6}])
def test_invalid_schema_or_identity_leaves_proof_pending(monkeypatch, output):
    monkeypatch.setenv('STRICTRECORDS_LM_STUDIO_ENABLED', '1')
    result = LMStudioValidator(FakeLocalServer(output)).validate_evidence('sub1', 'STUDY', 'Worked on calculus notes', [picture()])
    assert result.score is None and result.validator_status == 'FAILED_RETRYABLE'


def test_disabled_provider_never_invokes_model(monkeypatch):
    monkeypatch.setenv('STRICTRECORDS_LM_STUDIO_ENABLED', '0')
    server = FakeLocalServer()
    result = LMStudioValidator(server).validate_evidence('sub1', 'STUDY', 'Worked on calculus notes', [picture()])
    assert result.score is None and not server.requests


def test_remote_host_not_accepted_as_local_provider(monkeypatch):
    monkeypatch.setenv('STRICTRECORDS_LM_STUDIO_URL', 'http://192.168.1.3:1234/v1')
    assert LMStudioValidator(FakeLocalServer()).probe()['ok'] is False


def test_valid_rejection_stops_chain_before_openai_and_ollama(monkeypatch):
    from core.taufa_ai_validator import TaufaAiValidator
    monkeypatch.setenv('STRICTRECORDS_LM_STUDIO_ENABLED', '1')
    server = FakeLocalServer()
    monkeypatch.setattr('core.lmstudio_validator.LMStudioValidator', lambda: LMStudioValidator(server))
    monkeypatch.setattr('core.openai_fallback_validator.OpenAiFallbackValidator', lambda: pytest.fail('A rejection must not try another provider'))
    result = TaufaAiValidator()._try_openai_fallback('sub1', 'STUDY', 'Worked on calculus notes', [picture()])
    assert result is not None and result.score == 0 and result.validation_provider == 'LM_STUDIO_FALLBACK'
