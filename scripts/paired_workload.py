#!/usr/bin/env python3
"""Run deployed JARs with a shared synthetic JMH fixture or check the saved observations."""
import argparse
import hashlib
import json
import math
import os
from pathlib import Path
import platform
import re
import statistics
import subprocess
import tempfile

from package_profiles import parse_json, privacy_check

ROOT = Path(__file__).resolve().parents[1]
SERVER = 'ominicat-server/target/ominicat-server.jar'
JAR = ROOT / 'ominicat-benchmarks/target/ominicat-benchmarks.jar'
FIXTURES = ROOT / 'ominicat-benchmarks/src/main/java/io/ominicat/benchmarks'
HEAP = ['-Xms512m', '-Xmx512m']
ARGS = ['-f', '1', '-wi', '3', '-i', '5', '-w', '500ms', '-r', '500ms', '-t', '1', '-foe', 'true', '-prof', 'gc']
BODY = 'ominicat-providers/src/main/java/io/ominicat/providers/'
CORE = 'ominicat-core/src/main/java/io/ominicat/core/'
CONVERSATION = 'ominicat-conversation/src/main/java/io/ominicat/conversation/'
TRANSPORT = 'ominicat-server/src/main/java/io/ominicat/server/'
WINDOW_FILES = [CONVERSATION + cls + '.java' for cls in (
    'ConversationEvaluatorProcessor', 'RollingEvaluation', 'DisjointIntervals', 'ConversationMetrics',
    'PolicyRules', 'LiteralSearch', 'Evidence', 'Turn', 'ConversationSnapshot')]
REORDERED = dict(
    method='evaluate', parameter='scenario', variants={'A': None, 'B': None},
    source=CONVERSATION + 'RollingEvaluation.java',
    shared=[CONVERSATION + cls + '.java' for cls in (
        'Turn', 'ConversationWindow', 'ConversationSnapshot', 'ConversationMetrics', 'OrderedIntervals',
        'ConversationEvaluatorProcessor', 'PolicyRules', 'TurnCandidates', 'LiteralSearch', 'Evidence')],
    added=[CONVERSATION + cls + '.java' for cls in ('WindowIntervals', 'UnorderedIntervals', 'IntervalCoverage')])
SPEAKER_TOTALS = dict(
    method='evaluate', parameter='scenario', variants={'A': None, 'B': None},
    source=CONVERSATION + 'UnorderedIntervals.java',
    shared=[CONVERSATION + name + '.java' for name in (
        'Turn', 'ConversationWindow', 'ConversationSnapshot', 'ConversationMetrics', 'IntervalCoverage',
        'RollingEvaluation', 'WindowIntervals', 'OrderedIntervals', 'ConversationEvaluatorProcessor',
        'PolicyRules', 'TurnCandidates', 'LiteralSearch', 'Evidence')])
WORKLOADS = {
    'live-rules': dict(fixture='LivePolicyProbe', method='evaluate', parameter='scenario',
        scenarios=['1-3', '1-64', '8-3', '8-64', '64-3', '64-64', '256-3', '256-64',
                   'uneven-3', 'uneven-64', 'even-3', 'even-64', 'mono-64', 'none-64', 'dense-8', 'mixed-64'],
        variants={'A': None, 'B': None}, source=CONVERSATION + 'RollingEvaluation.java',
        shared=[CONVERSATION + cls + '.java' for cls in (
            'Turn', 'ConversationWindow', 'ConversationSnapshot', 'ConversationMetrics', 'OrderedIntervals',
            'WindowIntervals', 'UnorderedIntervals', 'IntervalCoverage', 'ConversationEvaluatorProcessor',
            'PolicyRules', 'RuleResult', 'EvaluationFrame', 'TurnCandidates', 'LiteralSearch', 'Evidence')]),
    'first-duration': dict(
        fixture='ReorderedDurationProbe', method='evaluate', parameter='scenario',
        scenarios=['1-256', '8-256', '1-10000', '8-10000', '32-10000', 'mixed1-10000',
                   'mixed2-10000', 'mixed8-10000', 'mixed32-10000', 'mixed8-256', 'batch8-10000',
                   'mixed-10000', 'skew-10000'],
        variants={'A': None, 'B': None}, source=CONVERSATION + 'ConversationMetrics.java',
        shared=[CONVERSATION + name + '.java' for name in (
            'Turn', 'ConversationWindow', 'ConversationSnapshot', 'OrderedIntervals',
            'RollingEvaluation', 'WindowIntervals', 'IntervalCoverage', 'UnorderedIntervals',
            'ConversationEvaluatorProcessor', 'PolicyRules', 'TurnCandidates', 'LiteralSearch', 'Evidence')]),
    'adjacent': dict(
        fixture='WindowIntervalProbe', method='evaluate', parameter='scenario',
        scenarios=[f'{kind}-{n}' for n in (256, 10000) for kind in (
            'gap', 'overlap', 'shared', 'nested', 'varied', 'reversed')],
        variants={'A': None, 'B': None}, source=CONVERSATION + 'OrderedIntervals.java',
        shared=[CONVERSATION + name + '.java' for name in (
            'Turn', 'ConversationWindow', 'ConversationSnapshot', 'ConversationMetrics',
            'RollingEvaluation', 'WindowIntervals', 'IntervalCoverage', 'UnorderedIntervals',
            'ConversationEvaluatorProcessor', 'PolicyRules', 'TurnCandidates', 'LiteralSearch', 'Evidence')]),
    'speaker-lookup': dict(SPEAKER_TOTALS, fixture='SpeakerLookupProbe', scenarios=[
        f'{kind}-{n}' for kind in ('steady', 'variable', 'rare', 'replace') for n in (256, 10000)]),
    'speaker-union': dict(SPEAKER_TOTALS, fixture='ReorderedDurationProbe', scenarios=[
        'skew-256', 'skew-10000', 'ties-256', 'ties-10000', 'mixed-256', 'mixed-10000', 'many-256',
        'many-10000', 'many64-10000', '256-10000', 'mixed256-10000']),
    'coverage-size': dict(
        fixture='ReorderedDurationProbe', method='evaluate', parameter='scenario',
        scenarios=['skew-256', 'skew-10000', 'ties-256', 'ties-10000', 'mixed-256', 'mixed-10000',
                   '1-10000', '8-10000', '32-10000', '256-10000', 'mixed32-10000', 'batch32-10000',
                   'many-256', 'many-10000', 'many64-10000'],
        variants={'A': None, 'B': None}, source=CONVERSATION + 'IntervalCoverage.java',
        shared=[CONVERSATION + name + '.java' for name in (
            'Turn', 'ConversationWindow', 'ConversationSnapshot', 'ConversationMetrics',
            'RollingEvaluation', 'WindowIntervals', 'OrderedIntervals', 'UnorderedIntervals',
            'ConversationEvaluatorProcessor', 'PolicyRules', 'TurnCandidates', 'LiteralSearch', 'Evidence')]),
    'time-order': dict(REORDERED, fixture='WindowIntervalProbe', scenarios=[
        f'{kind}-{n}' for n in (256, 10000) for kind in ('gap', 'overlap', 'nested', 'reversed')]),
    'time-series': dict(REORDERED, fixture='ReorderedDurationProbe', scenarios=[
        'skew-256', 'skew-10000', 'ties-256', 'ties-10000', '1-256', '8-256', '32-256', '64-256',
        '1-10000', '8-10000', '32-10000', '64-10000', '256-10000',
        'mixed-256', 'mixed-10000', 'mixed8-10000', 'mixed32-10000', 'mixed256-10000',
        'mixed1-10000', 'mixed2-10000', 'mixed4-10000', 'mixed16-10000', 'mixed64-10000',
        'mixed8-256', 'mixed32-256', 'batch8-10000', 'batch32-10000', 'batch64-10000',
        'batch256-10000']),
    'excerpts': dict(fixture='EvaluationProbe', method='evaluate', parameter='scenario',
                     scenarios=['turn-256', 'turn-10000', 'dense-256', 'dense-10000', 'wide-256',
                                'wide-10000', 'excerpt-256', 'excerpt-10000', 'repeat-wide-256'],
                     variants={'A': None, 'B': None}, source=CONVERSATION + 'RollingEvaluation.java',
                     shared=[CONVERSATION + cls + '.java' for cls in ('ConversationWindow', 'ConversationMetrics',
                             'PolicyRules', 'LiteralSearch', 'Evidence', 'ConversationEvaluatorProcessor',
                             'OrderedIntervals', 'RuleResult', 'EvaluationFrame')]),
    'reports': dict(fixture='EvaluationProbe', method='evaluate', parameter='scenario',
                    scenarios=['turn-256', 'turn-10000', 'dense-10000', 'repeat-10000',
                               'wide-256', 'wide-10000', 'repeat-wide-256', 'repeat-wide-10000'],
                    variants={'A': None, 'B': None}, source=CONVERSATION + 'ConversationEvaluatorProcessor.java',
                    shared=[CONVERSATION + cls + '.java' for cls in ('ConversationWindow', 'ConversationMetrics',
                            'PolicyRules', 'LiteralSearch', 'Evidence', 'RollingEvaluation', 'OrderedIntervals',
                            'RuleResult', 'EvaluationFrame')]),
    'speaker-totals': dict(fixture='SpeakerTotalsProbe', method='evaluate', parameter='scenario',
                           scenarios=['1-256', '2-256', '8-256', '64-256', '1-10000', '2-10000', '16-10000'],
                           variants={'A': None, 'B': None}, source=CONVERSATION + 'OrderedIntervals.java',
                           shared=[CONVERSATION + cls + '.java' for cls in ('ConversationWindow', 'ConversationMetrics',
                                   'ConversationEvaluatorProcessor', 'PolicyRules', 'RollingEvaluation', 'Turn')]),
    'intervals': dict(fixture='WindowIntervalProbe', method='evaluate', parameter='scenario',
                      scenarios=[f'{kind}-{n}' for n in (256, 10000) for kind in ('gap', 'overlap', 'shared', 'nested', 'reversed')],
                      variants={'A': None, 'B': None}, source=CONVERSATION + 'RollingEvaluation.java',
                      shared=[CONVERSATION + cls + '.java' for cls in ('ConversationWindow', 'ConversationMetrics',
                              'ConversationEvaluatorProcessor', 'PolicyRules', 'LiteralSearch', 'Evidence')],
                      removed=[CONVERSATION + 'DisjointIntervals.java'], added=[CONVERSATION + 'OrderedIntervals.java']),
    'short-templates': dict(fixture='ShortPromptProbe', method='render', parameter='scenario',
                            scenarios=['fresh-voice', 'fresh-latest', 'fresh-multiple', 'voice',
                                       'latest', 'multiple', 'eight', 'transcript'],
                            variants={'A': None, 'B': None}, source=CONVERSATION + 'PromptTemplate.java',
                            shared=[CONVERSATION + name + '.java' for name in (
                                'ConversationWindow', 'PromptTemplateProcessor', 'Turn', 'ConversationSnapshot')]),
    'window-prompt': dict(fixture='PromptRenderProbe', method='render', parameter='scenario',
                          scenarios=[f'{n}-{history}' for n in (32, 256, 10000)
                                     for history in ('none', 'full', 'trimmed')],
                          variants={'A': None, 'B': None}, source=CONVERSATION + 'ConversationWindow.java',
                          shared=[CONVERSATION + 'PromptTemplateProcessor.java', CONVERSATION + 'PromptTemplate.java',
                                  CONVERSATION + 'Turn.java', CONVERSATION + 'ConversationSnapshot.java'],
                          helpers=['PromptCostProbe.java']),
    'window-eval': dict(fixture='EvaluationProbe', method='evaluate', parameter='scenario',
                        scenarios=['turn-256', 'turn-10000', 'dense-10000', 'repeat-10000'],
                        variants={'A': None, 'B': None}, source=CONVERSATION + 'ConversationWindow.java',
                        shared=WINDOW_FILES),
    'window-restore': dict(fixture='LiteralEvaluationProbe', method='evaluate', parameter='scenario',
                           scenarios=['restore-256', 'restore-10000', 'han-10000', 'mixed-10000'],
                           variants={'A': None, 'B': None}, source=CONVERSATION + 'ConversationWindow.java',
                           shared=WINDOW_FILES),
    'mixed-search': dict(fixture='LiteralEvaluationProbe', method='evaluate', parameter='scenario',
                         scenarios=['ascii', 'han', 'mixed', 'early', 'late', 'restore-256', 'restore-10000',
                                    'han-10000', 'mixed-10000'],
                         variants={'A': None, 'B': None}, source=CONVERSATION + 'LiteralSearch.java',
                         shared=[CONVERSATION + name + '.java' for name in [
                             'PolicyRules', 'ConversationMetrics', 'ConversationWindow', 'ConversationEvaluatorProcessor',
                             'RollingEvaluation', 'DisjointIntervals']]),
    'phrase-setup': dict(fixture='RegistryCreateProbe', method='create', parameter='scenario', worker_teardown=True,
                         scenarios=['policies', 'policies-8'], variants={'A': None, 'B': None},
                         source=CONVERSATION + 'LiteralSearch.java',
                         shared=[CORE + 'spi/PluginRegistry.java', CORE + 'WorkerThreads.java',
                                 CONVERSATION + 'ConversationEvaluatorFactory.java', CONVERSATION + 'PolicyRules.java']),
    'checkpoints': dict(fixture='StepSnapshotProbe', method='checkpoint', parameter='scenario',
                        scenarios=[f'{kind}-{n}' for kind in ('read', 'write', 'commit', 'restore') for n in (32, 1024, 10000)],
                        variants={'A': None, 'B': None}, source=CONVERSATION + 'flow/StepFlowProcessor.java',
                        shared=[CONVERSATION + 'flow/StepFlowFactory.java', CORE + 'Frame.java']),
    'plugin-types': dict(fixture='PluginTypeProbe', method='construct', parameter='scenario',
                         scenarios=['short', 'ordinary', 'limit', 'stages', 'descriptions', 'registration'],
                         variants={'A': None, 'B': None}, source=CORE + 'spi/ProcessorFactory.java',
                         shared=[CORE + 'spi/PluginRegistry.java', CORE + 'spi/ProcessorDescription.java',
                                 TRANSPORT + 'RuntimeConfig.java']),
    'speech-default': dict(fixture='ProviderDeadlineProbe', method='exchange', parameter='scenario',
                           worker_teardown=True, scenarios=['speech-640', 'speech-48000', 'speech-48000-idle'],
                           variants={'A': None, 'B': None}, source=BODY + 'SpeechFactory.java',
                           shared=[BODY + 'CompatibleClient.java', BODY + 'PublisherInputStream.java',
                                   BODY + 'BodyDeadline.java', CORE + 'Frame.java'], extra=BODY + 'SpeechPcm.java'),
    'split': dict(fixture='ChannelSplitProbe', method='split', parameter='scenario',
                  scenarios=['1-320', 'same-320', '2-320', '6-320', '32-320', '2-16001', '6-16000', '2-64000'],
                  variants={'A': None, 'B': None}, source=BODY + 'AudioChannelSplitFactory.java',
                  shared=[CORE + 'Frame.java']),
    'inline-media': dict(fixture='WireDecodeProbe', method='read', parameter='scenario',
                         scenarios=['audio-640', 'audio-3840', 'audio-48k', 'image-64k', 'image-512k', 'image-studio',
                                    'image-envelope', 'image-escaped', 'transcript', 'text-64k', 'utf8-64k', 'many-values'],
                         variants={'A': 'inbound', 'B': 'inbound'}, source=TRANSPORT + 'InboundFrames.java',
                         shared=[TRANSPORT + 'FrameCodec.java', TRANSPORT + 'PlainText.java', CORE + 'Frame.java'],
                         extra=TRANSPORT + 'InlineMedia.java'),
    'text-read': dict(fixture='WireDecodeProbe', method='read', parameter='scenario',
                      scenarios=['text', 'bilingual', 'escaped', 'text-64k', 'escape-64k', 'utf8-64k',
                                 'transcript', 'audio-640', 'image-64k'],
                      variants={'A': 'inbound', 'B': 'inbound'}, source=TRANSPORT + 'InboundFrames.java',
                      shared=[TRANSPORT + 'FrameCodec.java', CORE + 'Frame.java'],
                      extra=TRANSPORT + 'PlainText.java'),
    'text-write': dict(fixture='WireEncodeProbe', method='message', parameter='scenario',
                       scenarios=['text', 'bilingual', 'unicode', 'ascii-64k', 'cjk-64k',
                                  'reject-utf8', 'text-envelope', 'transcript', 'audio-640'],
                       variants={'A': 'encoded', 'B': 'encoded'}, source=TRANSPORT + 'OutboundFrames.java',
                       shared=[TRANSPORT + 'FrameCodec.java', CORE + 'Frame.java'],
                       extra=TRANSPORT + 'PlainText.java'),
    'plain-strings': dict(fixture='WireDecodeProbe', method='read', parameter='scenario',
                          scenarios=['audio-640', 'audio-48k', 'image-64k', 'image-512k', 'image-envelope',
                                     'text-64k', 'escape-64k', 'utf8-64k', 'many-values'],
                          variants={'A': 'inbound', 'B': 'inbound'}, source=TRANSPORT + 'InboundFrames.java',
                          shared=[TRANSPORT + 'FrameCodec.java', CORE + 'Frame.java']),
    'inbound': dict(fixture='WireDecodeProbe', method='read', parameter='scenario',
                    scenarios=['text', 'transcript', 'audio-640', 'audio-3840', 'audio-48k', 'image-64k', 'image-512k',
                               'text-64k', 'utf8-64k'],
                    variants={'A': 'legacy', 'B': 'inbound'}, source=TRANSPORT + 'FrameCodec.java',
                    shared=[TRANSPORT + 'OminiCatServer.java', CORE + 'Frame.java'], extra=TRANSPORT + 'InboundFrames.java'),
    'media': dict(fixture='MediaSnapshotProbe', method='snapshot', parameter='scenario',
                  scenarios=['pcm-640', 'pcm-3840', 'direct-640', 'image-96', 'image-64k', 'image-1m',
                             'decode-pcm', 'decode-thumbnail', 'decode-image'],
                  variants={'A': None, 'B': None}, source=CORE + 'Frame.java',
                  shared=[TRANSPORT + 'FrameCodec.java']),
    'unicode-wire': dict(fixture='WireEncodeProbe', method='message', parameter='scenario',
                      scenarios=['text', 'unicode', 'transcript', 'text-envelope', 'ascii-64k', 'cjk-64k',
                                 'reject-utf8', 'audio-640'],
                      variants={'A': 'encoded', 'B': 'encoded'}, source=TRANSPORT + 'OutboundFrames.java',
                      shared=[TRANSPORT + 'OminiCatServer.java', TRANSPORT + 'FrameCodec.java', CORE + 'Frame.java']),
    'builder': dict(fixture='PipelineBuildProbe', method='invoke', parameter='scenario',
                    scenarios=['build-1', 'build-4', 'build-16', 'build-64', 'mixed-4', 'mixed-64',
                               'first-4', 'first-64', 'steady-1', 'steady-4', 'steady-16'],
                    variants={'A': None, 'B': None}, source=CORE + 'Pipeline.java',
                    shared=[CORE + name + '.java' for name in ('PipelineSession', 'Frame', 'WorkerThreads')],
                    helpers=['DirectStateProbe.java', 'SessionSetupProbe.java']),
    'routing': dict(fixture='SessionRoutingProbe', method='invoke', parameter='scenario', worker_teardown=True,
                    scenarios=['raw-direct-4', 'raw-session-1', 'raw-session-4', 'raw-session-16',
                               'envelope-session-4', 'raw-async-4', 'envelope-async-4', 'audio-direct-4', 'image-direct-4'],
                    variants={'A': None, 'B': None}, source=CORE + 'Pipeline.java',
                    shared=[CORE + name + '.java' for name in ('PipelineSession', 'EnvelopeProcessor', 'Frame', 'WorkerThreads', 'SynchronousSink')],
                    helpers=['DirectStateProbe.java', 'AsyncContinuationProbe.java', 'SessionSetupProbe.java']),
    'result-codec': dict(fixture='ResultEncodingProbe', method='encode', parameter='scenario',
                         scenarios=['step', 'small', 'wide', 'wrapped', 'dense', 'foreign'],
                         variants={'A': 'tree', 'B': 'direct'}, source=TRANSPORT + 'FrameCodec.java',
                         extra=TRANSPORT + 'BundledFrames.java',
                         shared=[TRANSPORT + 'OminiCatServer.java', TRANSPORT + 'OutboundFrames.java',
                                 CORE + 'FrameEnvelope.java', *[CONVERSATION + cls + '.java' for cls in (
                                     'EvaluationFrame', 'ConversationMetrics', 'RuleResult', 'Evidence',
                                     'flow/StepFlowProcessor')]]),
    'wire-text': dict(fixture='WireEncodeProbe', method='message', parameter='scenario',
                      scenarios=['text', 'unicode', 'transcript', 'text-envelope', 'ascii-64k', 'cjk-64k',
                                 'reject-utf8', 'audio-640'],
                      variants={'A': 'encoded', 'B': 'encoded'}, source=TRANSPORT + 'OutboundFrames.java',
                      shared=[TRANSPORT + 'OminiCatServer.java', TRANSPORT + 'FrameCodec.java', CORE + 'Frame.java']),
    'wire': dict(fixture='WireEncodeProbe', method='message', parameter='scenario',
                 scenarios=['text', 'unicode', 'audio-640', 'audio-32k', 'image-64k', 'envelope', 'reject-64k',
                            'transcript', 'reject-text'],
                 variants={'A': 'legacy', 'B': 'encoded'}, source=TRANSPORT + 'FrameCodec.java',
                 shared=[TRANSPORT + 'OminiCatServer.java', CORE + 'Frame.java'], extra=TRANSPORT + 'OutboundFrames.java'),
    'chat-upload': dict(fixture='ChatUploadProbe', method='exchange', parameter='scenario', worker_teardown=True,
                        scenarios=['text', 'first', 'text-64k', 'text-cjk', 'image-96', 'image-64k', 'image-1m'],
                        variants={'A': None, 'B': None}, source=BODY + 'ChatFactory.java',
                        shared=[CORE + 'Frame.java', *[BODY + name + '.java' for name in (
                            'CompatibleClient', 'ChatDelta', 'SseLines', 'PublisherInputStream', 'BodyDeadline')]],
                        extra=BODY + 'ChatRequest.java'),
    'upload': dict(fixture='TranscriptionUploadProbe', worker_teardown=True, method='submit', parameter='scenario',
                   scenarios=['append-tiny', 'append-640', 'append-large', 'post-short', 'post-long', 'post-limit'],
                   variants={'A': None, 'B': None}, source=BODY + 'TranscriptionFactory.java',
                   shared=[BODY + 'CompatibleClient.java', CORE + 'Frame.java'], extra=BODY + 'PcmUtterance.java'),
    'retirement': dict(fixture='HandleRetirementProbe', method='retire', parameter='scenario', worker_teardown=True,
                       scenarios=['random-1', 'random-64', 'random-512', 'reverse-512'],
                       variants={'A': None, 'B': None}, source=CORE + 'PipelineSession.java',
                       shared=[CORE + file for file in ('Pipeline.java', 'WorkerThreads.java', 'AsyncEmitter.java')]),
    'deadline': dict(fixture='ProviderDeadlineProbe', method='exchange', parameter='scenario', worker_teardown=True,
                     scenarios=['chat-1', 'chat-128', 'chat-128-idle', 'speech-640', 'speech-48000', 'speech-48000-idle'],
                     variants={'A': None, 'B': None}, source=BODY + 'CompatibleClient.java',
                     shared=[BODY + name + '.java' for name in [
                         'PublisherInputStream', 'ChatFactory', 'SpeechFactory', 'SseLines']],
                     extra=BODY + 'BodyDeadline.java'),
    'cancel-cycle': dict(fixture='ResetCycleProbe', method='cycle', parameter='handles', worker_teardown=True,
                  scenarios=['0', '1', '4', '64'], variants={'A': None, 'B': None},
                  source=CORE + 'PipelineSession.java',
                  shared=[CORE + file for file in ('Pipeline.java', 'WorkerThreads.java', 'AsyncEmitter.java')]),
    'registry': dict(fixture='RegistryCreateProbe', method='create', parameter='scenario', worker_teardown=True,
                     scenarios=['legacy', 'echo', 'policies', 'legacy-8', 'echo-8', 'policies-8'],
                     variants={'A': None, 'B': None}, source=CORE + 'spi/PluginRegistry.java',
                     shared=[CORE + 'spi/ProcessorFactory.java', CORE + 'WorkerThreads.java',
                             TRANSPORT + 'PipelineAssembly.java', CORE + 'PipelineSession.java',
                             CONVERSATION + 'ConversationEvaluatorFactory.java', CONVERSATION + 'PromptTemplateFactory.java',
                             CONVERSATION + 'flow/StepFlowFactory.java',
                             *[BODY + name + 'Factory.java' for name in [
                                 'Echo', 'AudioChannelSplit', 'RmsVad', 'TranscriptGate', 'Chat', 'Speech', 'Transcription']]],
                     extra=CORE + 'spi/ConcurrentProcessorFactory.java'),
    'response': dict(fixture='ResponseBytesProbe', method='materialize', parameter='scenario',
                     scenarios=['fixed-96', 'fixed-640', 'fixed-48000', 'fixed-1048576', 'chunked-96',
                                'chunked-48000', 'chunked-1048576', 'fragmented-8192'],
                     variants={'A': 'legacy', 'B': 'sized'}, source=BODY + 'CompatibleClient.java',
                     shared=[BODY + file for file in ('PublisherInputStream.java', 'TranscriptionFactory.java',
                                                       'SpeechFactory.java')]),
    'vad': dict(fixture='VadFrameProbe', method='detect', parameter='scenario',
                scenarios=[f'{k}-{b}' for b in (640, 3840, 32000) for k in ('quiet', 'active', 'tail')]
                          + ['near-32000'],
                variants={'A': None, 'B': None}, source=BODY + 'RmsVadFactory.java',
                shared=[CORE + 'Frame.java'], extra=BODY + 'PcmEnergy.java'),
    'sse': dict(fixture='SseStreamProbe', method='stream', parameter='scenario',
                scenarios=['one', 'ascii', 'unicode-cr', 'fragmented', 'multiline', 'comment-32k', 'payload-16k'],
                variants={'A': None, 'B': None}, source=BODY + 'ChatFactory.java',
                shared=[BODY + 'CompatibleClient.java'], extra=BODY + 'SseLines.java'),
    'journal': dict(fixture='JournalPageProbe', worker_teardown=True, method='page', parameter='scenario',
                    scenarios=['append', 'idle', 'repeat', 'alternating', 'rolling', 'concurrent'],
                    variants={'A': None, 'B': None}, source=TRANSPORT + 'ActivityJournal.java',
                    shared=[TRANSPORT + 'ActivitySession.java']),
    'prompt': dict(fixture='PromptRenderProbe', method='render', parameter='scenario',
                   scenarios=[f'{n}-{history}' for n in [32, 256, 10000] for history in ['none', 'full', 'trimmed']],
                   variants={'A': None, 'B': None}, source=CONVERSATION + 'PromptTemplateProcessor.java',
                   shared=[CONVERSATION + 'ConversationWindow.java'], extra=CONVERSATION + 'PromptTemplate.java',
                   helpers=['PromptCostProbe.java']),
    'literal': dict(fixture='LiteralEvaluationProbe', method='evaluate', parameter='scenario',
                    scenarios=['ascii', 'han', 'mixed', 'early', 'late', 'restore-256', 'restore-10000',
                               'han-10000', 'mixed-10000'],
                    variants={'A': None, 'B': None}, source=CONVERSATION + 'PolicyRules.java',
                    shared=[CONVERSATION + name + '.java' for name in [
                        'ConversationMetrics', 'ConversationWindow', 'ConversationEvaluatorProcessor',
                        'RollingEvaluation', 'DisjointIntervals']],
                    added=[CONVERSATION + 'LiteralSearch.java']),
    'pressure': dict(fixture='FullQueueProbe', method='reject', parameter='capacity', worker_teardown=True,
                     scenarios=['1', '64', '65536'], variants={'A': None, 'B': None}, source=CORE + 'WorkerThreads.java'),
    'worker': dict(fixture='TaskCancellationProbe', method='roundTrip', parameter='scenario', worker_teardown=True,
                   scenarios=['single', 'batch-64', 'cancel-1', 'cancel-64', 'reverse-1024'],
                   variants={'A': 'legacy', 'B': 'reclaim'}, source=CORE + 'WorkerThreads.java'),
    'evaluation': dict(fixture='EvaluationProbe', method='evaluate', parameter='scenario',
                       scenarios=['early', 'late', 'absent', 'missing', 'ratio', 'turn-256', 'turn-10000',
                                  'dense-10000', 'repeat-10000'],
                       variants={'A': None, 'B': None}, source=CONVERSATION + 'PolicyRules.java',
                       shared=[CONVERSATION + file for file in ['ConversationMetrics.java', 'ConversationWindow.java',
                                                                'ConversationEvaluatorProcessor.java']]),
    'composite': dict(fixture='CompositeCallProbe', method='invoke', parameter='scenario',
                      scenarios=['single', 'multi', 'silent', 'captured', 'timeout', 'new-timeout', 'envelope', 'raw'],
                      variants={'A': None, 'B': None}, source=CORE + 'FallbackProcessor.java',
                      shared=[CORE + name + '.java' for name in (
                          'SynchronousSink', 'ParallelProcessor', 'EnvelopeProcessor', 'FrameEnvelope', 'Frame')]),
    'branch-call': dict(fixture='ParallelJoinProbe', method='join', parameter='scenario', worker_teardown=True,
                        scenarios=['1-0', '4-1', '2-4096'],
                        variants={'A': None, 'B': None}, source=CORE + 'ParallelProcessor.java',
                        shared=[CORE + 'WorkerThreads.java', CORE + 'SynchronousSink.java']),
    'parallel': dict(fixture='ParallelJoinProbe', method='join', parameter='scenario', worker_teardown=True,
                     scenarios=['1-0', '1-1', '4-1', '8-4', '4-256', '2-4096'],
                     variants={'A': None, 'B': None}, source=CORE + 'ParallelProcessor.java',
                     shared=[CORE + 'WorkerThreads.java', CORE + 'SynchronousSink.java']),
    'fork-failure': dict(fixture='ParallelRecoveryProbe', method='call', parameter='scenario', worker_teardown=True,
                         scenarios=['success-1', 'success-4', 'recover-1', 'recover-4', 'recover-16'],
                         variants={'A': 'original', 'B': 'reset'}, source=CORE + 'ParallelProcessor.java',
                         shared=[CORE + name + '.java' for name in ('WorkerThreads', 'SynchronousSink', 'FallbackProcessor')]),
    'fork-reset': dict(fixture='ParallelJoinProbe', method='join', parameter='scenario', worker_teardown=True,
                     scenarios=['1-0', '1-1', '4-1', '8-4', '4-256', '2-4096',
                                  '1-1-wide', '4-11-wide', '2-3001-wide'],
                     variants={'A': None, 'B': None}, source=CORE + 'ParallelProcessor.java',
                     shared=[CORE + 'WorkerThreads.java', CORE + 'SynchronousSink.java']),
    'reset': dict(fixture='TranscriptResetProbe', method='exercise', parameter='scenario',
                  scenarios=['256-0', '256-1', '10000-0', '10000-1', '10000-8', '10000-33',
                             '10000-100', '10000-101', '10000-2048', '256-256', 'commit'],
                  variants={'A': None, 'B': None}, source=BODY + 'TranscriptGateFactory.java'),
    'body': dict(fixture='BodyReadProbe', method='readBatch', scenarios=['64', '4096'], parameter='bytes',
                 variants={'A': 'legacy', 'B': 'default', 'C': 'idle'}, source=BODY + 'CompatibleClient.java',
                 extra=BODY + 'PublisherInputStream.java'),
}


# Repeat all steady direct controls with longer warmup on the construction builds.
# Empty paths and lengths between growth points, including the five-stage voice chain.
WORKLOADS['builder-sizes'] = dict(WORKLOADS['builder'],
                                  scenarios=['build-0', 'build-3', 'build-5', 'build-9', 'build-33', 'build-63',
                                             'mixed-5', 'first-0', 'first-1', 'first-5', 'steady-0', 'steady-5'])

# Exercise the same seven public paths as DirectStateProbe on the shared deployment class path.
WORKLOADS['direct-route'] = dict(WORKLOADS['routing'],
                                 scenarios=['raw-direct-1', 'raw-direct-4', 'raw-direct-16', 'envelope-direct-4',
                                            'raw-session-4', 'audio-direct-4', 'image-direct-4'])

WORKLOADS['builder-steady'] = dict(WORKLOADS['builder'], warmup_iterations=16,
                                  scenarios=['steady-1', 'steady-4', 'steady-16'])
# Repeat the first seven routing cases with the private generation-aware FIFO.
WORKLOADS['inbox'] = dict(WORKLOADS['routing'], scenarios=WORKLOADS['routing']['scenarios'][:7],
                          source=CORE + 'PipelineSession.java', added=[CORE + 'SessionQueue.java'],
                          shared=[CORE + name + '.java' for name in (
                              'Pipeline', 'EnvelopeProcessor', 'Frame', 'WorkerThreads', 'SynchronousSink')])
WORKLOADS['live-cancellation'] = dict(
    fixture='SessionQueueProbe', method='burst', parameter='scenario', worker_teardown=True,
    scenarios=['checked-worker-1', 'checked-worker-16', 'checked-worker-512', 'checked-callback-1',
               'checked-callback-512', 'worker-512', 'callback-512'],
    variants={'A': None, 'B': None}, source=CORE + 'PipelineSession.java',
    shared=[CORE + name + '.java' for name in (
        'SessionQueue', 'SessionOptions', 'Pipeline', 'Frame', 'AsyncEmitter', 'SynchronousSink')])
WORKLOADS['active-owner'] = dict(
    WORKLOADS['retirement'],
    shared=[*WORKLOADS['live-cancellation']['shared'], CORE + 'WorkerThreads.java'])
_ACTIONS = CORE + 'CancellationActions.java'
WORKLOADS['action-slots'] = dict(
    fixture='CancellationOrderProbe', method='batch', parameter='scenario',
    scenarios=['fifo-2-wide', 'fifo-256', 'fifo-65536', 'rolling-256', 'rolling-65536', 'reverse-65536',
               'middle-256', 'middle-65536', 'middle-1000000', 'random-65536', 'cancel-65536'],
    variants={'A': None, 'B': None}, source=_ACTIONS, shared=[CORE + 'Frame.java'])
WORKLOADS['action-retire'] = dict(
    WORKLOADS['active-owner'], source=_ACTIONS,
    shared=[*WORKLOADS['active-owner']['shared'], CORE + 'PipelineSession.java'],
    scenarios=['fifo-2', 'fifo-3', 'fifo-256', 'fifo-8192', 'fifo-8193', 'fifo-8194', 'fifo-65536',
               'random-512', 'reverse-512', 'random-65536', 'reverse-65536'])
WORKLOADS['queue-cursor'] = dict(
    fixture='SessionQueueProbe', method='burst', parameter='scenario', worker_teardown=True,
    scenarios=['input-1', 'input-512', 'worker-1', 'worker-16', 'worker-512', 'worker-1024',
               'callback-1', 'callback-512', 'mixed-512'],
    variants={'A': None, 'B': None}, source=CORE + 'SessionQueue.java',
    shared=[CORE + name + '.java' for name in (
        'PipelineSession', 'SessionOptions', 'Pipeline', 'Frame', 'WorkerThreads', 'SynchronousSink')])
WORKLOADS['session-reset'] = dict(
    WORKLOADS['queue-cursor'],
    scenarios=['input-1', 'worker-1', 'worker-512', 'worker-4096', 'worker-65536',
               'worker-131073', 'worker-1000000', 'callback-512', 'mixed-512', 'mixed-65536'])
WORKLOADS['session-reset-mixed'] = dict(
    WORKLOADS['session-reset'], scenarios=['mixed-512', 'mixed-65536'])
# Hold the FIFO implementation fixed for the incremental release and callback comparisons.
WORKLOADS['policy-start'] = dict(WORKLOADS['excerpts'],
    scenarios=['one-live-256', 'one-turn-256', 'one-turn-10000', 'one-dense-10000', 'one-wide-10000', 'one-excerpt-10000',
               'two-live-256', 'two-turn-256', 'two-turn-10000', 'two-dense-10000', 'two-wide-10000', 'two-excerpt-10000'])
WORKLOADS['policy-next'] = dict(WORKLOADS['excerpts'])
WORKLOADS['turn-commit'] = dict(fixture='TurnCommitProbe', method='commit', parameter='scenario',
    scenarios=['fill-1', 'fill-8', 'fill-256', 'fill-10000', 'cycle-256', 'cycle-10000',
               'duplicate-8', 'duplicate-256', 'duplicate-10000', 'revised-256', 'revised-10000',
               'paired-256', 'paired-10000', 'equalhash-256', 'equalhash-10000', 'reset-256', 'reset-10000'],
    variants={'A': None, 'B': None}, source=CONVERSATION + 'ConversationWindow.java',
    shared=[CORE + 'Frame.java', CONVERSATION + 'Turn.java', CONVERSATION + 'ConversationSnapshot.java',
            CONVERSATION + 'ConversationMetrics.java'])
WORKLOADS['turn-preload'] = dict(WORKLOADS['policy-start'],
    scenarios=['one-live-256', 'one-turn-256', 'one-turn-10000', 'one-excerpt-10000', 'two-excerpt-10000',
               'one-wide-10000'],
    shared=[*WORKLOADS['policy-start']['shared'], CONVERSATION + 'TurnCandidates.java', CONVERSATION + 'Turn.java'])
WORKLOADS['preload-total'] = dict(WORKLOADS['turn-preload'],
    shared=[*WORKLOADS['policy-start']['shared'], CONVERSATION + 'Turn.java'],
    added=[CONVERSATION + 'TurnCandidates.java'])

WORKLOADS['wide-start'] = dict(WORKLOADS['excerpts'], fixture='WidePolicyProbe',
    scenarios=['sparse-8-256', 'sparse-16-256', 'sparse-64-256', 'sparse-64-10000', 'rare-64-10000',
               'dense-64-10000', 'short-64-10000', 'cjk-64-10000', 'mixed-64-10000', 'long-64-256',
               'twice-64-10000', 'pairs-64-10000', 'numbered-64-10000', 'frequent-64-10000',
               'end-64-256', 'end-64-10000'], added=[CONVERSATION + 'TurnCandidates.java'])
WORKLOADS['turn-shapes'] = dict(WORKLOADS['wide-start'],
    scenarios=['sparse-8-256', 'sparse-64-10000', 'dense-64-10000', 'frequent-64-10000'])
WORKLOADS['first-hits'] = dict(WORKLOADS['wide-start'], added=[],
    shared=[*WORKLOADS['excerpts']['shared'], CONVERSATION + 'TurnCandidates.java', CONVERSATION + 'Turn.java'],
    scenarios=[*WORKLOADS['wide-start']['scenarios'], 'dense-64-256', 'distinct-64-10000', 'split-64-10000',
               'repeat-64-10000', 'shared-64-10000'])
WORKLOADS['dense-combined'] = dict(WORKLOADS['turn-shapes'],
    shared=[*WORKLOADS['excerpts']['shared'], CONVERSATION + 'Turn.java'],
    scenarios=[*WORKLOADS['turn-shapes']['scenarios'], 'dense-64-256', 'distinct-64-10000', 'split-64-10000',
               'repeat-64-10000', 'shared-64-10000'])
WORKLOADS['numbered-phrases'] = dict(
    fixture='NumberedPhraseProbe', method='evaluate', parameter='scenario',
    scenarios=['digits', 'status', 'item', 'common', 'chinese', 'sku', 'sku-late', 'sku-early',
               'ascii', 'han', 'accent', 'short', 'symbol', 'repeated'],
    variants={'A': None, 'B': None}, source=CONVERSATION + 'LiteralSearch.java',
    shared=[CONVERSATION + name + '.java' for name in (
        'RuleResult', 'Evidence', 'Turn', 'PolicyRules', 'ConversationSnapshot', 'ConversationWindow', 'TurnCandidates')])
WORKLOADS['numbered-reports'] = dict(WORKLOADS['first-hits'],
    scenarios=['dense-64-256', 'dense-64-10000', 'distinct-64-10000', 'split-64-10000', 'repeat-64-10000',
               'shared-64-10000', 'sparse-64-256', 'sparse-64-10000', 'numbered-64-10000', 'mixed-64-10000',
               'long-64-256'])
WORKLOADS['wide-next'] = dict(WORKLOADS['excerpts'], added=[CONVERSATION + 'TurnCandidates.java'],
    scenarios=['one-live-256', 'one-turn-256', 'one-wide-10000', 'two-wide-10000', 'wide-256', 'wide-10000'])

WORKLOADS['release'] = dict(WORKLOADS['cancel-cycle'],
                            shared=[*WORKLOADS['cancel-cycle']['shared'], CORE + 'SessionQueue.java'])
WORKLOADS['release-batch'] = dict(
    WORKLOADS['cancel-cycle'], scenarios=['0', '1', '4', '64', '512', '1024'],
    shared=WORKLOADS['cancel-cycle']['shared'] + [CORE + 'SessionQueue.java'])
WORKLOADS['group-emission'] = dict(WORKLOADS['live-cancellation'], extra=CORE + 'CancellationActions.java')
WORKLOADS['group-retire'] = dict(WORKLOADS['active-owner'], extra=CORE + 'CancellationActions.java')
WORKLOADS['group-cycle'] = dict(WORKLOADS['release-batch'], extra=CORE + 'CancellationActions.java')
WORKLOADS['callback'] = dict(WORKLOADS['inbox'], scenarios=['raw-session-4', 'raw-async-4', 'envelope-async-4'],
                             added=[], shared=[*WORKLOADS['inbox']['shared'], CORE + 'SessionQueue.java'])
# Compare normal exchanges after repeating the deadline check at delivery.
WORKLOADS['delivery'] = dict(fixture='ProviderDeadlineProbe', method='exchange', parameter='scenario',
                             worker_teardown=True, variants={'A': None, 'B': None}, source=BODY + 'CompatibleClient.java',
                             scenarios=['chat-1', 'chat-128-idle', 'speech-640', 'speech-48000-idle'],
                             shared=[*WORKLOADS['deadline']['shared'], CORE + 'Frame.java',
                                     *[BODY + name + '.java' for name in ('BodyDeadline', 'ChatRequest', 'ChatDelta')]])
WORKLOADS['delivery-asr'] = dict(fixture='TranscriptionUploadProbe', method='submit', parameter='scenario',
                                 worker_teardown=True, variants={'A': None, 'B': None}, source=BODY + 'TranscriptionFactory.java',
                                 scenarios=['post-short', 'post-long'],
                                 shared=[*WORKLOADS['upload']['shared'], BODY + 'PcmUtterance.java',
                                         BODY + 'PublisherInputStream.java', BODY + 'BodyDeadline.java'])
WORKLOADS['media-write'] = dict(
    fixture='WireEncodeProbe', method='message', parameter='scenario',
    scenarios=['text', 'transcript', 'audio-640', 'audio-960',
               'audio-480', 'audio-1920', 'audio-3840', 'audio-4800', 'audio-7680',
               'audio-32k', 'image-64k', 'image-studio',
               'envelope', 'text-envelope', 'envelope-960', 'escaped-stream', 'reject-64k', 'reject-stream', 'reject-mime', 'reject-role',
               'reject-both', 'reject-expanded'],
    variants={'A': 'encoded', 'B': 'encoded'}, source=TRANSPORT + 'OutboundFrames.java',
    shared=[TRANSPORT + 'FrameCodec.java', TRANSPORT + 'PlainText.java', CORE + 'Frame.java',
            CORE + 'FrameEnvelope.java'], added=[TRANSPORT + 'MediaOutput.java', TRANSPORT + 'MediaBytes.java'])
CONTROL_CASES = ['start', 'turn-end', 'end', 'interrupt', 'interrupt-envelope', 'text', 'transcript']
CONTROL_SOURCES = [TRANSPORT + 'FrameCodec.java', TRANSPORT + 'PlainText.java',
                   CORE + 'Frame.java', CORE + 'FrameEnvelope.java']
WORKLOADS['control-read'] = dict(
    fixture='WireDecodeProbe', method='read', parameter='scenario', scenarios=[*CONTROL_CASES, 'spaced'],
    variants={'A': 'inbound', 'B': 'inbound'}, source=TRANSPORT + 'InboundFrames.java',
    shared=[*CONTROL_SOURCES, TRANSPORT + 'InlineMedia.java'], extra=TRANSPORT + 'ControlFrames.java')
WORKLOADS['transcript-read'] = dict(
    fixture='WireDecodeProbe', method='read', parameter='scenario',
    scenarios=['transcript', 'transcript-short', 'transcript-studio', 'transcript-legacy', 'transcript-caption',
               'transcript-escape', 'transcript-extra', 'transcript-large', 'transcript-envelope',
               'text', 'audio-640', 'turn-end'],
    variants={'A': 'inbound', 'B': 'inbound'}, source=TRANSPORT + 'InboundFrames.java',
    shared=[*CONTROL_SOURCES, TRANSPORT + 'InlineMedia.java', TRANSPORT + 'ControlFrames.java',
            TRANSPORT + 'JsonBytes.java'], extra=TRANSPORT + 'PlainTranscript.java')
WORKLOADS['audio-fields'] = dict(
    fixture='WireDecodeProbe', method='read', parameter='scenario',
    scenarios=['audio-640', 'audio-positioned', 'audio-track', 'audio-3840', 'audio-48k',
               'audio-escaped', 'audio-extra', 'image-64k', 'transcript', 'transcript-escape', 'transcript-extra', 'transcript-envelope', 'turn-end'],
    variants={'A': 'inbound', 'B': 'inbound'}, source=TRANSPORT + 'InlineMedia.java',
    shared=[*CONTROL_SOURCES, TRANSPORT + 'InboundFrames.java', TRANSPORT + 'ControlFrames.java',
            TRANSPORT + 'JsonBytes.java', TRANSPORT + 'PlainTranscript.java'], extra=TRANSPORT + 'PlainFields.java')
WORKLOADS['media-scan'] = dict(
    fixture='WireDecodeProbe', method='read', parameter='scenario',
    scenarios=['audio-640', 'audio-positioned', 'audio-3840', 'audio-48k', 'image-64k', 'image-512k',
               'image-studio', 'image-escaped', 'image-unicode', 'image-extra', 'image-moved',
               'image-studio-extra', 'image-studio-note', 'image-envelope', 'text-64k',
               'transcript', 'turn-end'],
    variants={'A': 'inbound', 'B': 'inbound'}, source=TRANSPORT + 'InlineMedia.java',
    shared=[*CONTROL_SOURCES, TRANSPORT + 'ControlFrames.java', TRANSPORT + 'JsonBytes.java',
            TRANSPORT + 'PlainFields.java', TRANSPORT + 'PlainTranscript.java'],
    changed=[TRANSPORT + 'InboundFrames.java'])
WORKLOADS['control-write'] = dict(
    fixture='WireEncodeProbe', method='message', parameter='scenario', scenarios=[*CONTROL_CASES, 'speech-started'],
    variants={'A': 'encoded', 'B': 'encoded'}, source=TRANSPORT + 'OutboundFrames.java',
    shared=[*CONTROL_SOURCES, TRANSPORT + 'MediaOutput.java', TRANSPORT + 'MediaBytes.java'],
    extra=TRANSPORT + 'ControlFrames.java')
WORKLOADS['result-wire'] = dict(
    fixture='WireEncodeProbe', method='message', parameter='scenario',
    scenarios=['result-' + name for name in ('step', 'small', 'sparse', 'wide', 'wrapped', 'chinese', 'emoji',
               'dense', 'dense-zh', 'reject', 'reject-zh', 'tight-zh', 'mixed', 'foreign', 'text', 'speech')],
    variants={'A': 'encoded', 'B': 'encoded'}, source=TRANSPORT + 'OutboundFrames.java',
    helpers=['ResultEncodingProbe.java'], added=[TRANSPORT + 'ResultOutput.java'],
    shared=[TRANSPORT + name + '.java' for name in ('FrameCodec', 'BundledFrames', 'PlainText', 'MediaOutput',
            'MediaBytes', 'ControlFrames', 'JsonBytes')] + [CORE + 'Frame.java', CORE + 'FrameEnvelope.java',
            *[CONVERSATION + name + '.java' for name in ('EvaluationFrame', 'ConversationMetrics', 'RuleResult',
                                                         'Evidence', 'flow/StepFlowProcessor')]])
_RESULT_WIRE = WORKLOADS['result-wire']
_RESULT_CODEC = [TRANSPORT + name + '.java' for name in ('BundledFrames', 'FrameCodec')]
WORKLOADS['evidence-wire'] = dict(
    _RESULT_WIRE, source=TRANSPORT + 'ResultOutput.java', added=[],
    shared=[_RESULT_WIRE['source'], *[p for p in _RESULT_WIRE['shared'] if p not in _RESULT_CODEC]],
    changed=_RESULT_CODEC,
    scenarios=[*_RESULT_WIRE['scenarios'], 'result-equal', 'result-pairs', 'result-near', 'result-distinct',
               'result-tight-distinct'])
WORKLOADS['transcript-write'] = dict(
    fixture='WireEncodeProbe', method='message', parameter='scenario',
    scenarios=['transcript', 'transcript-mixed', 'transcript-envelope', 'transcript-260',
               'transcript-2080', 'transcript-cjk', 'transcript-ascii',
               'transcript-digits', 'transcript-last', 'transcript-tail-emoji', 'transcript-cjk-exact',
               'transcript-escape', 'transcript-emoji', 'transcript-long-id', 'reject-transcript', 'reject-role',
               'text', 'audio-960', 'interrupt'],
    variants={'A': 'encoded', 'B': 'encoded'}, source=TRANSPORT + 'FrameCodec.java',
    shared=[TRANSPORT + 'OutboundFrames.java', TRANSPORT + 'PlainText.java', TRANSPORT + 'MediaOutput.java',
            TRANSPORT + 'MediaBytes.java', TRANSPORT + 'ControlFrames.java', CORE + 'Frame.java',
            CORE + 'FrameEnvelope.java'], extra=TRANSPORT + 'JsonBytes.java')
WORKLOADS['text-count'] = dict(
    fixture='WireEncodeProbe', method='message', parameter='scenario',
    scenarios=['text', 'bilingual', 'unicode', 'ascii-64k', 'cjk-64k', 'prose-64k', 'capital-64k',
               'latin-64k', 'mixed-64k', 'emoji-64k', 'escape-last', 'reject-utf8',
               'text-envelope', 'transcript', 'audio-640'],
    variants={'A': 'encoded', 'B': 'encoded'}, source=TRANSPORT + 'PlainText.java',
    shared=[TRANSPORT + 'OutboundFrames.java', TRANSPORT + 'FrameCodec.java', CORE + 'Frame.java'])

# Separate the warmup sensitivity of all three synchronous session depths.
WORKLOADS['routing-steady'] = dict(WORKLOADS['routing'], warmup_iterations=16,
                                   scenarios=['raw-session-1', 'raw-session-4', 'raw-session-16'])
# Keep the original trial and recheck late warmup effects on large joins.
WORKLOADS['fork-steady'] = dict(WORKLOADS['fork-reset'], warmup_iterations=16,
                                scenarios=['4-256', '2-4096', '2-3001-wide'])
# Recheck every original upload case with 10 ms PCM and mixed fragmentation controls.
WORKLOADS['utterance'] = dict(WORKLOADS['upload'], scenarios=[
    'append-tiny', 'append-320', 'append-640', 'append-mixed', 'append-large', 'post-short', 'post-long', 'post-limit'])
WORKLOADS['pcm-progress'] = dict(
    fixture='ProviderDeadlineProbe', method='exchange', parameter='scenario', worker_teardown=True,
    scenarios=['pcm-640', 'pcm-960', 'pcm-48000', 'pcm-48000-idle', 'pcm-240002-idle', 'speech-48000'],
    variants={'A': 'disabled', 'B': 'disabled', 'C': 'content'}, source=BODY + 'SpeechFactory.java',
    shared=[BODY + name + '.java' for name in ('SpeechPcm', 'SpeechTurn', 'CompatibleClient', 'BodyDeadline',
                                              'ResponseBudget', 'ProviderTimeout', 'ProviderTimers',
                                              'PublisherInputStream', 'Options')])
WORKLOADS['content-timeout'] = dict(
    fixture='ProviderDeadlineProbe', method='exchange', parameter='scenario', worker_teardown=True,
    scenarios=['chat-1', 'chat-128', 'chat-128-idle', 'chat-128-comments', 'chat-1024', 'speech-640'],
    variants={'A': 'disabled', 'B': 'disabled', 'C': 'content'}, source=BODY + 'ChatFactory.java',
    shared=[BODY + name + '.java' for name in ('CompatibleClient', 'BodyDeadline', 'PublisherInputStream',
                                              'ChatDelta', 'SseLines', 'ChatRequest', 'SpeechFactory', 'Options')],
    extra=BODY + 'ResponseBudget.java')
WORKLOADS['timer-close'] = dict(
    fixture='ProviderDeadlineProbe', method='exchange', parameter='scenario', worker_teardown=True,
    scenarios=WORKLOADS['content-timeout']['scenarios'], variants={'A': 'content', 'B': 'content'},
    source=BODY + 'PublisherInputStream.java',
    shared=[BODY + name + '.java' for name in ('CompatibleClient', 'BodyDeadline', 'ResponseBudget', 'ChatFactory',
                                              'ChatDelta', 'SseLines', 'ChatRequest', 'SpeechFactory', 'SpeechPcm', 'Options')])
WORKLOADS['timeout-phases'] = dict(WORKLOADS['content-timeout'],
    scenarios=['chat-1', 'chat-128', 'chat-128-idle', 'chat-128-comments', 'chat-1024',
               'speech-640', 'speech-48000', 'speech-48000-idle'],
    variants={'A': 'content', 'B': 'content'}, extra=BODY + 'ProviderTimeout.java',
    shared=[*WORKLOADS['content-timeout']['shared'], TRANSPORT + 'ServerMetrics.java',
            TRANSPORT + 'WebSocketEndpoint.java', TRANSPORT + 'WebSocketWrites.java', TRANSPORT + 'DeadlineStage.java', *[BODY + filename + '.java' for filename in (
                'ResponseBudget', 'QueueDeadline', 'QueuedProvider', 'ProviderTimers', 'SpeechTurn')]])
WORKLOADS['mic-ingress'] = dict(
    fixture='MicrophoneIngressProbe', method='submit', parameter='scenario',
    scenarios=['timed-1', 'timed-25', 'timed-256', 'timed-500', 'queued-500', 'sync-25', 'sync-500'],
    variants={'A': None, 'B': None}, source=BODY + 'QueuedProvider.java',
    shared=[*[CORE + name + '.java' for name in ('Frame', 'Pipeline', 'PipelineSession', 'WorkerThreads',
                                                 'SessionQueue', 'spi/PluginRegistry')],
            *[BODY + name + '.java' for name in ('TranscriptionFactory', 'PcmUtterance', 'CompatibleClient',
                                                 'QueueDeadline', 'ProviderTimers', 'Options')]])
WORKLOADS['queue-alarms'] = dict(
    fixture='QueueAlarmProbe', method='submit', parameter='scenario', worker_teardown=True,
    scenarios=['live-1', 'live-16', 'live-256', 'live-1024', 'held-1', 'held-16', 'held-256', 'held-1024',
               'disabled-256'],
    variants={'A': None, 'B': None}, source=BODY + 'QueueDeadline.java',
    shared=[CORE + 'WorkerThreads.java', *[BODY + name + '.java' for name in (
        'QueuedProvider', 'ProviderTimers', 'ProviderTimeout', 'SpeechFactory', 'SpeechTurn', 'Options')]])
WORKLOADS['event-window'] = dict(
    fixture='SseStreamProbe', method='stream', parameter='scenario',
    scenarios=[*WORKLOADS['sse']['scenarios'], 'metadata', 'mixed', 'padded'],
    variants={'A': None, 'B': None}, source=BODY + 'ChatFactory.java',
    shared=[CORE + 'Frame.java', *[BODY + name + '.java' for name in
            ('ChatDelta', 'SseLines', 'CompatibleClient', 'BodyDeadline', 'ResponseBudget', 'PublisherInputStream')]])
WORKLOADS['event-window-http'] = dict(
    fixture='ProviderDeadlineProbe', method='exchange', parameter='scenario', worker_teardown=True,
    scenarios=['chat-1', 'chat-128', 'chat-128-idle', 'chat-128-comments', 'chat-1024'],
    variants={'A': 'content', 'B': 'content'}, source=BODY + 'ChatFactory.java',
    shared=[*WORKLOADS['event-window']['shared'], *[BODY + name + '.java' for name in
            ('ChatRequest', 'QueuedProvider', 'ProviderTimers', 'ProviderTimeout', 'Options')]])
WORKLOADS['events'] = dict(WORKLOADS['sse'], extra=BODY + 'ChatDelta.java',
                           shared=[BODY + name + '.java' for name in ('SseLines', 'CompatibleClient', 'BodyDeadline')])
# Repeat the original HTTP comparison from before independent deadline enforcement.
WORKLOADS['events-http'] = dict(WORKLOADS['deadline'], added=[BODY + 'ChatDelta.java'])
# Independently repeat the short speech control outside the six-case HTTP matrix.
WORKLOADS['speech-control'] = dict(WORKLOADS['events-http'], scenarios=['speech-640'])
WORKLOADS['echo-identity'] = dict(
    WORKLOADS['registry'], scenarios=['echo', 'echo-8'], source=BODY + 'EchoFactory.java',
    shared=[CORE + name + '.java' for name in ('Pipeline', 'WorkerThreads', 'spi/ProcessorFactory',
                                               'spi/ConcurrentProcessorFactory', 'spi/PluginRegistry')]
           + [BODY + 'Options.java'])
WORKLOADS['journal-write'] = dict(WORKLOADS['journal'], scenarios=['append', 'rolling'])
WORKLOADS['rolling'] = dict(WORKLOADS['evaluation'], added=[
    CONVERSATION + 'RollingEvaluation.java', CONVERSATION + 'DisjointIntervals.java'])


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def schedule(spec):
    sides = list(spec['variants'])
    for block in range(3):
        start = block % len(sides)
        order = sides[start:] + sides[:start]
        for side in order + order[::-1]:
            yield block + 1, side


def source_files(spec, side):
    paths = [spec['source'], *spec.get('shared', []), *spec.get('changed', [])]
    if side == 'A':
        paths.extend(spec.get('removed', []))
    if side == 'B':
        paths.extend(spec.get('added', []))
        if 'extra' in spec:
            paths.append(spec['extra'])
    return paths


def interval_sources(paths, present):
    """Earlier evaluation profiles name the predecessor. Require exactly one implementation."""
    earlier = CONVERSATION + 'DisjointIntervals.java'
    current = CONVERSATION + 'OrderedIntervals.java'
    if earlier in paths and not present(earlier):
        return [current if path == earlier else path for path in paths]
    return paths


def fixture_files(spec):
    return [spec['fixture'] + '.java', 'DeploymentProbe.java', *spec.get('helpers', [])]


def fingerprints(base, spec):
    files = {name: sha(FIXTURES / name) for name in fixture_files(spec)}
    variants = {}
    for side, root in [('A', base), ('B', ROOT)]:
        sources = source_files(spec, side)
        if 'removed' not in spec:
            sources = interval_sources(sources, lambda path: (root / path).is_file())
        variants[side] = dict(jar=sha(root / SERVER), sources={path: sha(root / path) for path in sources})
    return dict(probe=sha(JAR), fixture=files, variants=variants)


def jmh_args(spec):
    args = ARGS.copy()
    args[args.index('-wi') + 1] = str(spec.get('warmup_iterations', 3))
    if spec.get('worker_teardown'):
        args[args.index('-i') + 1] = '6'
    return args


def measurements(ns, allocated, transcript, spec):
    if not spec.get('worker_teardown'):
        return dict(ns=ns, bytes=allocated)
    # The last JMH iteration also shuts down workers before the GC profiler's
    # snapshot. Keep that observation separate, even when the counter looks normal.
    rounds = re.split(r'^Iteration\s+\d+:', transcript, flags=re.MULTILINE)[1:]
    if (len(ns) != 6 or len(rounds) != 6 or len(allocated) not in (5, 6)
            or any('gc.alloc.rate.norm:' not in r for r in rounds[:5])
            or ('gc.alloc.rate.norm:' in rounds[5]) != (len(allocated) == 6)):
        raise ValueError('incomplete pre-teardown iteration')
    return dict(ns=ns[:5], bytes=allocated[:5],
                teardown=dict(ns=ns[5], bytes=allocated[5] if len(allocated) == 6 else None))


def environment(feature=17):
    jvm = subprocess.check_output(['java', '-version'], stderr=subprocess.STDOUT, text=True).splitlines()
    if feature not in (17, 21, 25) or len(jvm) != 3 or f'version "{feature}.' not in jvm[0]:
        raise ValueError(f'expected Java {feature}')
    cpu = platform.processor() or platform.machine()
    if platform.system() == 'Darwin':
        cpu = subprocess.check_output(['sysctl', '-n', 'machdep.cpu.brand_string'], text=True).strip()
    return dict(cpu=cpu, processors=os.cpu_count(), os=platform.platform(), arch=platform.machine(), jvm=jvm)


def collect(base, name):
    spec = WORKLOADS[name]
    hashes = fingerprints(base, spec)
    iterations = 6 if spec.get('worker_teardown') else 5
    host = environment()
    data = dict(workload=name, host=host, hashes=hashes, heap=HEAP, args=jmh_args(spec), rows=[])
    entry = 'io.ominicat.benchmarks.' + spec['fixture'] + '.' + spec['method']
    with tempfile.TemporaryDirectory() as scratch:
        path = Path(scratch) / 'jmh.json'
        for block, side in schedule(spec):
            dist = 'A' if side == 'A' else 'B'
            jar = (base if dist == 'A' else ROOT) / SERVER
            params = ['-p', spec['parameter'] + '=' + ','.join(spec['scenarios'])]
            mode = spec['variants'][side]
            if mode:
                params += ['-p', 'mode=' + mode]
            command = ['java', *HEAP, '-Dominicat.serverSha256=' + hashes['variants'][dist]['jar'],
                       '-Dominicat.probeSha256=' + hashes['probe'], '-cp', os.pathsep.join([str(jar), str(JAR)]),
                       'org.openjdk.jmh.Main', '^' + entry.replace('.', r'\.') + '$', *params,
                       *data['args'], '-rf', 'json', '-rff', str(path)]
            print('Block', block, 'variant', side, flush=True)
            path.unlink(missing_ok=True)
            run = subprocess.run(command, timeout=300, stdout=subprocess.PIPE, text=True)
            print(run.stdout, flush=True)
            run.check_returncode()
            logs = run.stdout.split('# Parameters: ')[1:]
            if len(logs) != len(spec['scenarios']):
                raise ValueError('missing parameter log')
            observations = parse_json('jmh', path.read_text())
            if len(observations) != len(spec['scenarios']):
                raise ValueError('missing or duplicated JMH cases')
            cases = {}
            for row in observations:
                key = row['params'][spec['parameter']]
                if (row['benchmark'] != entry or row['params'].get('mode') != mode or row['forks'] != 1
                        or (row['warmupTime'], row['measurementTime']) != ('500 ms', '500 ms')
                        or row['threads'] != 1 or row['warmupIterations'] != spec.get('warmup_iterations', 3)
                        or row['measurementIterations'] != iterations
                        or row['primaryMetric']['scoreUnit'] != 'ns/op'
                        or row['secondaryMetrics']['gc.alloc.rate.norm']['scoreUnit'] != 'B/op'):
                    raise ValueError('wrong JMH configuration')
                token = spec['parameter'] + ' = ' + key
                matches = [log for log in logs if token in log.splitlines()[0].strip('()').split(', ')]
                if key in cases or len(matches) != 1:
                    raise ValueError('duplicate or mismatched case')
                cases[key] = measurements(row['primaryMetric']['rawData'][0],
                                          row['secondaryMetrics']['gc.alloc.rate.norm']['rawData'][0], matches[0], spec)
            if set(cases) != set(spec['scenarios']):
                raise ValueError('wrong parameter matrix')
            data['rows'].append(dict(block=block, variant=side, cases=cases))
    if fingerprints(base, spec) != hashes:
        raise ValueError('source or JAR changed during collection')
    return data


def valid_sample(value):
    return type(value) in (float, int) and math.isfinite(value) and value >= 0


def summarize(data):
    spec = WORKLOADS[data['workload']]
    if data['args'] != jmh_args(spec) or data['heap'] != HEAP or 'version "17.' not in data['host']['jvm'][0]:
        raise ValueError('unexpected JMH settings')
    hashes = data['hashes']
    values = [hashes['probe'], *hashes['fixture'].values()]
    for side in 'AB':
        artifacts = hashes['variants'][side]
        paths = source_files(spec, side)
        if 'removed' not in spec:
            paths = interval_sources(paths, artifacts['sources'].__contains__)
        sources = set(paths)
        if set(artifacts['sources']) != sources:
            raise ValueError('missing workload source hash')
        values.extend([artifacts['jar'], *artifacts['sources'].values()])
    if (hashes['variants']['A']['jar'] == hashes['variants']['B']['jar']
            or set(hashes['fixture']) != set(fixture_files(spec))
            or any(len(x) != 64 or set(x) - set('0123456789abcdef') for x in values)):
        raise ValueError('invalid fingerprints')
    for row, (block, side) in zip(data['rows'], schedule(spec), strict=True):
        if (row['block'], row['variant'], set(row['cases'])) != (block, side, set(spec['scenarios'])):
            raise ValueError('incomplete block, order or parameters')
        for sample in row['cases'].values():
            if spec.get('worker_teardown'):
                extra = sample.get('teardown', {})
                if (set(extra) != {'ns', 'bytes'} or not valid_sample(extra['ns']) or extra['ns'] <= 0
                        or extra['bytes'] is not None and not valid_sample(extra['bytes'])):
                    raise ValueError('invalid teardown observation')
            for key in ('ns', 'bytes'):
                measured = sample[key]
                if len(measured) != 5 or not all(map(valid_sample, measured)):
                    raise ValueError('invalid JMH sample')
                if key == 'ns' and min(measured) <= 0:
                    raise ValueError('invalid timing')
    for case in spec['scenarios']:
        baseline = []
        for side in spec['variants']:
            observations = [r['cases'][case] for r in data['rows'] if r['variant'] == side]
            times = [statistics.mean(r['ns']) for r in observations]
            alloc = statistics.mean(statistics.mean(r['bytes']) for r in observations)
            if side == 'A':
                baseline = times
            ratios = [sum(baseline[i:i+2]) / sum(times[i:i+2]) for i in range(0, 6, 2)]
            print(f'{case} {side}: {statistics.mean(times):.2f} ns/op [{min(times):.2f}, {max(times):.2f}], '
                  f'{alloc:.3f} B/op, {statistics.mean(ratios):.2f}x [{min(ratios):.2f}, {max(ratios):.2f}]')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('file', type=Path)
    parser.add_argument('--base', type=Path, help='built baseline checkout')
    parser.add_argument('--collect', choices=WORKLOADS)
    args = parser.parse_args()
    if bool(args.collect) != bool(args.base) or (args.collect and args.file.exists()):
        parser.error('collection requires --base, --collect and an unused output path')
    raw = ((json.dumps(collect(args.base.resolve(), args.collect), indent=2, allow_nan=False) + '\n').encode()
           if args.collect else args.file.read_bytes())
    summarize(parse_json('workload', privacy_check('workload', raw)))
    if args.collect:
        with args.file.open('xb') as output:
            output.write(raw)
