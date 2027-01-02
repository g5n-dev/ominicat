#!/usr/bin/env python3
"""Collect and recheck HTTP and WebSocket exchanges on one host."""
import argparse
import json
import os
from pathlib import Path
import re
import statistics
import subprocess
import tempfile

from paired_workload import BODY, CONVERSATION, ROOT, SERVER, HEAP, environment, parse_json, privacy_check, schedule, sha

TRANSPORT = 'ominicat-server/src/main/java/io/ominicat/server/'
CORE = 'ominicat-core/src/main/java/io/ominicat/core/'
WEB = 'ominicat-server/src/main/resources/web/'
PROBES = 'validation/transport/'
WORKLOADS = {
    'configured': dict(fixture='ConfiguredRoundTrip', warmup=512, samples=1024,
                       cases={'text': 1, 'quiet': 1, 'voice': 1, 'interrupt': 3, 'image': 1, 'conversation': 3},
                       shared=['config/demo.yaml', 'config/studio.yaml', 'config/conversation.yaml'],
                       changed=[TRANSPORT + 'FrameCodec.java', CORE + 'PipelineSession.java', CORE + 'Pipeline.java',
                                CORE + 'Frame.java', CORE + 'spi/PluginRegistry.java', CORE + 'spi/ProcessorFactory.java',
                                BODY + 'EchoFactory.java', BODY + 'Options.java', BODY + 'RmsVadFactory.java', BODY + 'TranscriptGateFactory.java',
                                CONVERSATION + 'ConversationWindow.java', CONVERSATION + 'PolicyRules.java',
                                CONVERSATION + 'ConversationEvaluatorProcessor.java'],
                       added=[TRANSPORT + 'BundledFrames.java', TRANSPORT + 'InboundFrames.java', TRANSPORT + 'PlainText.java', TRANSPORT + 'InlineMedia.java',
                              TRANSPORT + 'OutboundFrames.java', TRANSPORT + 'MediaOutput.java', TRANSPORT + 'ResultOutput.java', TRANSPORT + 'MediaBytes.java', TRANSPORT + 'ControlFrames.java', TRANSPORT + 'JsonBytes.java',
                              TRANSPORT + 'PipelineAssembly.java',
                              TRANSPORT + 'SessionDeadline.java', TRANSPORT + 'ServerMetrics.java', TRANSPORT + 'ServerCapacity.java',
                              TRANSPORT + 'WebSocketEndpoint.java', TRANSPORT + 'WebSocketWrites.java', TRANSPORT + 'DeadlineStage.java', TRANSPORT + 'WriteDeadline.java',
                              CORE + 'SessionQueue.java',
                              BODY + 'PcmEnergy.java', CONVERSATION + 'RollingEvaluation.java',
                              CONVERSATION + 'LiteralSearch.java', CONVERSATION + 'TurnCandidates.java', CONVERSATION + 'OrderedIntervals.java',
                              *[CONVERSATION + cls + '.java' for cls in ('WindowIntervals', 'UnorderedIntervals', 'IntervalCoverage')]],
                       helpers=['ominicat-server/src/test/java/io/ominicat/server/RawWebSocketClient.java'],
                       classes=['RawWebSocketClient.class', 'RawWebSocketClient$Message.class']),
    'runtime-view': dict(fixture='RuntimeView', warmup=4096, samples=8192,
                         iterations={'http-1': (256, 512), 'http-64': (256, 512)},
                         cases={'render-1': 1, 'render-8': 1, 'render-64': 1, 'http-1': 1, 'http-64': 1},
                         shared=[CORE + 'WorkerThreads.java'],
                         changed=[TRANSPORT + 'RuntimeSnapshot.java'], added=[], helpers=[], classes=[]),
    'speech-pcm': dict(fixture='SpeechRoundTrip', warmup=64, samples=128, modes=('A', 'B', 'C'),
                       iterations={'paced-1s': (2, 5), 'paced-3s': (2, 5), 'paced-5s': (2, 5)},
                       cases={'short': 3, 'one-second': {'A': 3, 'B': 52, 'C': 7},
                              'three-seconds': {'A': 3, 'B': 152, 'C': 17},
                              'paced-1s': {'A': 3, 'B': 52, 'C': 7},
                              'paced-3s': {'A': 3, 'B': 152, 'C': 17},
                              'paced-5s': {'A': 3, 'B': 252, 'C': 27}},
                       shared=[TRANSPORT + 'FrameCodec.java', TRANSPORT + 'OutboundFrames.java',
                               TRANSPORT + 'InboundFrames.java', TRANSPORT + 'PlainText.java', TRANSPORT + 'InlineMedia.java',
                               CORE + 'Frame.java', CORE + 'PipelineSession.java',
                               BODY + 'SpeechFactory.java', BODY + 'SpeechPcm.java', BODY + 'CompatibleClient.java',
                               BODY + 'PublisherInputStream.java', BODY + 'BodyDeadline.java'],
                       helpers=['validation/transport/SynthesisPeer.java',
                                'ominicat-server/src/test/java/io/ominicat/server/RawWebSocketClient.java'],
                       classes=['SynthesisPeer.class', 'RawWebSocketClient.class', 'RawWebSocketClient$Message.class']),
    'flush': dict(fixture='BurstRoundTrip', warmup=768, samples=2048, modes=('A', 'B', 'C'),
                  cases={'one': 1, 'four': 4, 'sixteen': 16, 'sixty-four': 64, 'audio': 17},
                  shared=[TRANSPORT + 'FrameCodec.java', TRANSPORT + 'OutboundFrames.java'],
                  helpers=['ominicat-server/src/test/java/io/ominicat/server/RawWebSocketClient.java'],
                  classes=['BurstRoundTrip$LeadingFlush.class', 'RawWebSocketClient.class',
                           'RawWebSocketClient$Message.class']),
    'wildcard': dict(fixture='ListenerLifecycle', warmup=64, samples=192,
                     cases={'loopback': 2, 'wildcard': 2},
                     shared=[TRANSPORT + 'PipelineAssembly.java', CORE + 'spi/PluginRegistry.java'],
                     added=[TRANSPORT + 'ListenerBinding.java'], helpers=[], classes=[]),
    'reset-limit': dict(fixture='ResetRoundTrip', warmup=1024, samples=4096,
                        cases={'disabled': 2, 'one': 2, 'sixteen': 2, 'cancel': 2, 'repeated': 5},
                        candidate_args=['deadline'],
                        shared=[TRANSPORT + 'FrameCodec.java', TRANSPORT + 'OutboundFrames.java',
                                TRANSPORT + 'SessionDeadline.java', CORE + 'WorkerThreads.java',
                                CORE + 'Pipeline.java', CORE + 'SessionQueue.java', CORE + 'EnvelopeProcessor.java'],
                        changed=[CORE + 'PipelineSession.java', TRANSPORT + 'RuntimeSnapshot.java'], added=[],
                        helpers=['ominicat-server/src/test/java/io/ominicat/server/RawWebSocketClient.java'],
                        classes=['ResetRoundTrip$1.class', 'ResetRoundTrip$2.class',
                                 'RawWebSocketClient.class', 'RawWebSocketClient$Message.class']),
    'drain-late': dict(fixture='SessionRoundTrip', warmup=64, samples=192,
                       cases={'one': 4, 'four': 4, 'sixteen': 4, 'delay': 4}, flags=['drain'],
                       shared=[TRANSPORT + 'FrameCodec.java', TRANSPORT + 'PipelineAssembly.java',
                               CORE + 'PipelineSession.java', CORE + 'WorkerThreads.java'],
                       changed=[TRANSPORT + 'SessionDeadline.java'], added=[],
                       helpers=['ominicat-server/src/test/java/io/ominicat/server/RawWebSocketClient.java'],
                       classes=['SessionRoundTrip$CountingFactory.class', 'SessionRoundTrip$CountingFactory$1.class',
                                'RawWebSocketClient.class', 'RawWebSocketClient$Message.class']),
    'startup': dict(fixture='SessionRoundTrip', warmup=64, samples=192,
                    cases={'one': 4, 'four': 4, 'sixteen': 4, 'delay': 4}, candidate_args=['deadline'],
                    shared=[TRANSPORT + 'FrameCodec.java', CORE + 'spi/PluginRegistry.java',
                            CORE + 'PipelineSession.java', CORE + 'WorkerThreads.java'],
                    changed=[TRANSPORT + 'PipelineAssembly.java', TRANSPORT + 'RuntimeSnapshot.java'],
                    added=[TRANSPORT + 'SessionDeadline.java'],
                    helpers=['ominicat-server/src/test/java/io/ominicat/server/RawWebSocketClient.java'],
                    classes=['SessionRoundTrip$CountingFactory.class', 'SessionRoundTrip$CountingFactory$1.class',
                             'RawWebSocketClient.class', 'RawWebSocketClient$Message.class']),
    'assembly': dict(fixture='SessionRoundTrip', warmup=64, samples=192,
                     cases={'one': 4, 'four': 4, 'sixteen': 4, 'delay': 4},
                     shared=[TRANSPORT + 'FrameCodec.java', CORE + 'spi/PluginRegistry.java',
                             CORE + 'EnvelopeProcessor.java', CORE + 'WorkerThreads.java'],
                     changed=[CORE + 'Pipeline.java', CORE + 'PipelineSession.java'],
                     added=[TRANSPORT + 'PipelineAssembly.java'],
                     helpers=['ominicat-server/src/test/java/io/ominicat/server/RawWebSocketClient.java'],
                     classes=['SessionRoundTrip$CountingFactory.class', 'SessionRoundTrip$CountingFactory$1.class',
                              'RawWebSocketClient.class', 'RawWebSocketClient$Message.class']),
    'assets': dict(fixture='AssetRoundTrip', warmup=256, samples=512,
                   cases={'index': 1, 'style': 1, 'script': 1, 'page': 3},
                   shared=[WEB + name for name in ('index.html', 'console.css', 'console.js')],
                   added=[TRANSPORT + 'StudioAsset.java'], helpers=[],
                   classes=['AssetRoundTrip$Request.class']),
}

def variants(spec):
    return spec.get('modes', ('A', 'B'))
WORKLOADS['timeout-counts'] = dict(WORKLOADS['drain-late'], changed=[],
                                  shared=[*WORKLOADS['drain-late']['shared'], TRANSPORT + 'SessionDeadline.java',
                                          TRANSPORT + 'RuntimeSnapshot.java'],
                                  added=[TRANSPORT + 'ServerMetrics.java'])
WORKLOADS['capacity'] = dict(WORKLOADS['timeout-counts'], changed=[],
                             shared=[*WORKLOADS['timeout-counts']['shared'], TRANSPORT + 'ServerMetrics.java'],
                             added=[TRANSPORT + 'ServerCapacity.java'])
WORKLOADS['writes'] = dict(WORKLOADS['flush'], flags=['writes'],
                           shared=[*WORKLOADS['flush']['shared'], TRANSPORT + 'WriteDeadline.java',
                                   TRANSPORT + 'ServerMetrics.java', TRANSPORT + 'ServerCapacity.java'])
WORKLOADS['yaml'] = dict(fixture='ConfigurationLoad', warmup=128, samples=512,
                         cases={'demo': 1, 'voice': 1},
                         shared=['config/demo.yaml', 'config/voice.yaml'], added=[], helpers=[], classes=[])
WORKLOADS['endpoint'] = dict(WORKLOADS['capacity'], changed=[],
                             shared=[*WORKLOADS['capacity']['shared'], TRANSPORT + 'ServerCapacity.java',
                                     TRANSPORT + 'WriteDeadline.java'],
                             added=[TRANSPORT + 'WebSocketEndpoint.java'])
WORKLOADS['control-reset'] = dict(
    WORKLOADS['reset-limit'], flags=['deadline'], candidate_args=[],
    shared=[*[TRANSPORT + name + '.java' for name in ('FrameCodec', 'PlainText', 'WebSocketEndpoint',
                                                      'ServerCapacity', 'ServerMetrics', 'RuntimeSnapshot',
                                                      'SessionDeadline', 'WriteDeadline')],
            *[CORE + name + '.java' for name in ('Frame', 'FrameEnvelope', 'Pipeline', 'PipelineSession',
                                                 'SessionQueue', 'WorkerThreads', 'EnvelopeProcessor')]],
    changed=[TRANSPORT + 'InboundFrames.java', TRANSPORT + 'OutboundFrames.java'],
    added=[TRANSPORT + 'ControlFrames.java'])
WORKLOADS['worker-expiry'] = dict(
    WORKLOADS['control-reset'],
    shared=[path for path in WORKLOADS['control-reset']['shared']
            if path not in {TRANSPORT + 'SessionDeadline.java', TRANSPORT + 'WebSocketEndpoint.java'}]
           + [TRANSPORT + name + '.java' for name in ('ControlFrames', 'InboundFrames', 'OutboundFrames',
                                                       'PipelineAssembly')],
    changed=[TRANSPORT + 'SessionDeadline.java', TRANSPORT + 'WebSocketEndpoint.java'], added=[])
_WORKER_BOUNDARY = dict(
    flags=['overlap'],
    shared=[path for path in WORKLOADS['worker-expiry']['shared'] if path != TRANSPORT + 'PipelineAssembly.java']
           + [TRANSPORT + 'SessionDeadline.java', CORE + 'spi/PluginRegistry.java'],
    changed=[TRANSPORT + 'PipelineAssembly.java', TRANSPORT + 'WebSocketEndpoint.java'], added=[])
WORKLOADS['assembly-drain'] = dict(WORKLOADS['drain-late'], **_WORKER_BOUNDARY)
WORKLOADS['reset-drain'] = dict(WORKLOADS['worker-expiry'], **_WORKER_BOUNDARY)
# Use the same burst and interrupt fixtures on both revisions. In the burst
# fixture, A means no write timer and C selects the deployed ten-second timer.
_HANDOFF = dict(
    shared=[*[TRANSPORT + name + '.java' for name in (
        'FrameCodec', 'ServerCapacity', 'ServerMetrics', 'RuntimeSnapshot', 'SessionDeadline', 'PlainText',
        'InboundFrames', 'OutboundFrames', 'MediaOutput', 'MediaBytes', 'ControlFrames', 'ActivitySession')],
        *[CORE + name + '.java' for name in ('Frame', 'FrameEnvelope', 'Pipeline', 'PipelineSession',
                                             'SessionQueue', 'WorkerThreads', 'EnvelopeProcessor')]],
    changed=[TRANSPORT + 'WebSocketEndpoint.java', TRANSPORT + 'WriteDeadline.java'],
    added=[TRANSPORT + 'WebSocketWrites.java'])
WORKLOADS['burst-writes'] = dict(
    {key: value for key, value in WORKLOADS['flush'].items() if key != 'modes'},
    flags=['writes', 'A'], **_HANDOFF)
WORKLOADS['burst-timed'] = dict(WORKLOADS['burst-writes'], flags=['writes', 'C'])
WORKLOADS['burst-reset'] = dict(WORKLOADS['control-reset'], **_HANDOFF)
# In the second comparison both servers already group WebSocket replies.
for _before, _after in [('burst-writes', 'reply-cost'), ('burst-timed', 'reply-timed'), ('burst-reset', 'reply-reset')]:
    WORKLOADS[_after] = dict(WORKLOADS[_before], shared=_HANDOFF['shared'] + _HANDOFF['changed'],
                             changed=[TRANSPORT + 'WebSocketWrites.java'], added=[])
# The original "audio" burst stops its first timer on the text echo.
# Each PCM case includes the echo and at least one verified audio frame.
WORKLOADS['pcm-replies'] = dict(WORKLOADS['burst-timed'], cases={
    'pcm-16k': 17, 'pcm-1': 2, 'pcm-4': 5, 'pcm-16': 17, 'pcm-32': 33})
WORKLOADS['pcm-replies-off'] = dict(WORKLOADS['pcm-replies'], flags=['writes', 'A'])
WORKLOADS['long-replies'] = dict(WORKLOADS['burst-timed'], cases={
    'text-32': 32, 'sixty-four': 64, 'text-96': 96, 'text-128': 128, 'text-256': 256})
# Same 10 s write policy on both builds. The bulk echo precedes the
# short request. Only replies still to be verified enter the timed count.
WORKLOADS['group-text'] = dict(WORKLOADS['reply-timed'], cases={
    'one': 1, 'four': 4, 'sixteen': 16, **WORKLOADS['long-replies']['cases']})
WORKLOADS['group-pcm'] = dict(WORKLOADS['reply-timed'], cases=WORKLOADS['pcm-replies']['cases'])
WORKLOADS['group-reset'] = dict(WORKLOADS['reply-reset'])
WORKLOADS['shared-loop'] = dict(
    WORKLOADS['reply-timed'], fixture='SharedLoopRoundTrip', flags=[],
    classes=['SharedLoopRoundTrip$1.class', 'RawWebSocketClient.class', 'RawWebSocketClient$Message.class'],
    cases={'alone': 1, 'same-64': 65, 'other-64': 65, 'same-128': 129, 'other-128': 129,
           'same-256': 257, 'other-256': 257, 'same-stalled': 1, 'other-stalled': 1})
# Collect the elapsed series time as well as per-request latency. Waiting
# for the next pair is outside the latency sample and inside the rate.
WORKLOADS['free-loop'] = dict(
    WORKLOADS['shared-loop'], spacing_ns=0,
    cases={k: v for k, v in WORKLOADS['shared-loop']['cases'].items() if not k.endswith('-64')})
WORKLOADS['rate-loop'] = dict(WORKLOADS['free-loop'], flags=['spaced'], spacing_ns=1_500_000)
WORKLOADS['fixed-loop'] = dict(WORKLOADS['free-loop'], flags=['fixed'], period_ns=2_000_000)
# Check the optional entry guard on setup, steady resets and an unguarded burst.
_STAGE_ENTRY = dict(
    shared=[path for path in WORKLOADS['reply-timed']['shared'] if path != TRANSPORT + 'WebSocketEndpoint.java']
           + [TRANSPORT + 'WebSocketWrites.java', CORE + 'spi/PluginRegistry.java'],
    changed=[TRANSPORT + 'PipelineAssembly.java', TRANSPORT + 'WebSocketEndpoint.java'],
    added=[TRANSPORT + 'DeadlineStage.java'])
WORKLOADS['entry-assembly'] = dict(WORKLOADS['assembly-drain'], **_STAGE_ENTRY)
WORKLOADS['entry-reset'] = dict(WORKLOADS['reset-drain'], **_STAGE_ENTRY)
WORKLOADS['entry-plain'] = dict(WORKLOADS['group-text'], cases={'one': 1, 'sixty-four': 64}, **_STAGE_ENTRY)
# After flush, all unfinished writes in that group share the same start time.
_WRITE_ALARM = dict(
    shared=[path for path in _STAGE_ENTRY['shared'] if path != TRANSPORT + 'WriteDeadline.java']
           + _STAGE_ENTRY['changed'] + _STAGE_ENTRY['added'],
    changed=[TRANSPORT + 'WriteDeadline.java'], added=[])
WORKLOADS['write-clock'] = dict(
    fixture='WriteAlarmTrial', warmup=16_384, samples=32_768,
    iterations={name: (524_288, 1_048_576) for name in ('single-8', 'pending-8', 'ready-8')},
    cases={name: 2 for name in ('single-8', 'pending-8', 'ready-8', 'ready-256', 'mixed-256',
                                 'pending-256', 'pending-512', 'single-256')},
    helpers=[], classes=['WriteAlarmTrial$1.class'], **_WRITE_ALARM)
WORKLOADS['clock-burst'] = dict(
    WORKLOADS['group-text'], cases={'one': 1, 'four': 4, 'sixteen': 16, 'sixty-four': 64,
                                    'text-256': 256, 'pcm-16': 17}, **_WRITE_ALARM)
WORKLOADS['clock-socket'] = dict(
    WORKLOADS['shared-loop'], cases={'same-256': 257, 'same-stalled': 1, 'other-stalled': 1}, **_WRITE_ALARM)
WORKLOADS['owned-stages'] = dict(
    WORKLOADS['entry-assembly'],
    shared=[src for src in _WRITE_ALARM['shared'] if src != TRANSPORT + 'PipelineAssembly.java']
           + _WRITE_ALARM['changed'] + [BODY + 'Options.java'],
    changed=[TRANSPORT + 'PipelineAssembly.java', BODY + 'EchoFactory.java'], added=[])
WORKLOADS['echo-preflight'] = dict(
    WORKLOADS['owned-stages'], fixture='EchoPreflight', cases={'one': 1, 'sixteen': 1, 'sixty-four': 1},
    warmup=4096, samples=8192, flags=[], helpers=[], classes=[])
WORKLOADS['owned-tail'] = dict(
    WORKLOADS['owned-stages'], warmup=512, samples=4096,
    cases={'one': 4, 'four': 4, 'sixteen': 4}, flags=['overlap-tail'])
WORKLOADS['configured-long'] = dict(
    WORKLOADS['configured'], cases={'quiet': 1, 'voice': 1, 'interrupt': 3, 'conversation': 3},
    warmup=4096, samples=8192, flags=['long'])
WORKLOADS['turn-timing'] = dict(
    WORKLOADS['configured'], fixture='TurnTiming', counters=True, warmup=4096, samples=8192,
    helpers=WORKLOADS['configured']['helpers'] + [PROBES + 'ConfiguredRoundTrip.java'],
    classes=WORKLOADS['configured']['classes'] + ['ConfiguredRoundTrip.class'],
    cases={'together': 3, 'wait': 3, 'together-long': 3, 'wait-long': 3},
    iterations={'together-long': (16384, 32768), 'wait-long': (16384, 32768)})
VOICE = dict(fixture='VoiceRoundTrip', config='config/voice.yaml', warmup=48, samples=128,
             helpers=WORKLOADS['speech-pcm']['helpers'], classes=WORKLOADS['speech-pcm']['classes'])
VOICE_SOURCES = [
    'config/voice.yaml', TRANSPORT + 'FrameCodec.java',
    *[CORE + name + '.java' for name in ('Frame', 'Pipeline', 'PipelineSession', 'spi/PluginRegistry', 'spi/ProcessorFactory')],
    *[BODY + name + '.java' for name in ('TranscriptionFactory', 'TranscriptGateFactory', 'ChatFactory',
                                       'SpeechFactory', 'CompatibleClient')],
    CONVERSATION + 'ConversationWindow.java', CONVERSATION + 'PromptTemplateProcessor.java']
VOICE_ADDITIONS = [
    *[TRANSPORT + name + '.java' for name in ('InboundFrames', 'OutboundFrames', 'PlainText', 'InlineMedia', 'BundledFrames', 'ResultOutput', 'MediaOutput', 'MediaBytes', 'ControlFrames', 'JsonBytes',
                                              'ServerCapacity', 'WebSocketEndpoint', 'WebSocketWrites', 'DeadlineStage', 'WriteDeadline',
                                             'ServerMetrics', 'SessionDeadline', 'PipelineAssembly')],
    CORE + 'SessionQueue.java', CONVERSATION + 'PromptTemplate.java',
    *[BODY + name + '.java' for name in ('BodyDeadline', 'ResponseBudget', 'PublisherInputStream', 'ChatRequest', 'ChatDelta',
                                       'PcmUtterance', 'SpeechPcm', 'SseLines')]]
WORKLOADS['voice-base'] = dict(VOICE, cases={'burst': 5}, flags=['A'],
                               shared=[], changed=VOICE_SOURCES + [BODY + 'Options.java'], added=VOICE_ADDITIONS)
WORKLOADS['voice-chunks'] = dict(
    VOICE, modes=('A', 'B'), shared=VOICE_SOURCES + VOICE_ADDITIONS + [BODY + 'Options.java'],
    cases={'burst': {'A': 5, 'B': 54}, 'paced-1s': {'A': 5, 'B': 54},
           'paced-5s': {'A': 5, 'B': 254}, 'delayed-5s': {'A': 5, 'B': 254}},
    iterations={'paced-1s': (2, 5), 'paced-5s': (2, 5), 'delayed-5s': (2, 5)})
SPEECH_FACTORY = BODY + 'SpeechFactory.java'
SPEECH_QUEUE = BODY + 'QueuedProvider.java'
SPEECH_DEPENDENCIES = [
    *VOICE_SOURCES, *VOICE_ADDITIONS, CORE + 'WorkerThreads.java', CORE + 'EnvelopeProcessor.java',
    CORE + 'AsyncEmitter.java', BODY + 'Options.java', TRANSPORT + 'ActivitySession.java']
WORKLOADS['speech-queue-off'] = dict(
    VOICE, cases={'burst': 54}, flags=['B'],
    shared=[path for path in SPEECH_DEPENDENCIES if path != SPEECH_FACTORY],
    changed=[SPEECH_FACTORY], added=[SPEECH_QUEUE])
WORKLOADS['speech-overlap'] = dict(
    VOICE, modes=('A', 'B'), shared=[*SPEECH_DEPENDENCIES, SPEECH_QUEUE],
    cases={'single-burst': 54, 'single-paced-1s': 54, 'pair-burst': 108,
           'pair-paced-1s': 108, 'pair-paced-5s': 508, 'pair-delayed-5s': 508},
    iterations={key: (2, 5) for key in ('single-paced-1s', 'pair-paced-1s', 'pair-paced-5s', 'pair-delayed-5s')})
UPSTREAM = [BODY + name + '.java' for name in ('ChatFactory', 'TranscriptionFactory', 'Options', 'SpeechFactory')]
UPSTREAM += [TRANSPORT + 'DeadlineStage.java', TRANSPORT + 'WebSocketEndpoint.java']
UPSTREAM_SOURCES = [*SPEECH_DEPENDENCIES, SPEECH_QUEUE]
GAPS = ('gap-0-asr', 'gap-500-asr', 'gap-500-chat', 'gap-5000-asr', 'gap-5000-chat')
WORKLOADS['upstream-off'] = dict(
    VOICE, cases={'burst': 5, 'upstream-burst': 54}, flags=['A'],
    shared=[path for path in UPSTREAM_SOURCES if path not in UPSTREAM],
    changed=UPSTREAM, added=[])
WORKLOADS['upstream-wait'] = dict(
    VOICE, modes=('A', 'B'), shared=UPSTREAM_SOURCES,
    cases={'upstream-burst': 54, **dict.fromkeys(GAPS, 108)},
    iterations=dict.fromkeys(GAPS, (2, 5)))
QUEUE_TIMING = [SPEECH_QUEUE, BODY + 'Options.java', BODY + 'CompatibleClient.java']
TIMER_FILES = [BODY + 'ProviderTimers.java', BODY + 'QueueDeadline.java']
WORKLOADS['queue-deadline-off'] = dict(
    VOICE, cases={'burst': 5, 'wait-burst': 54}, flags=['A'],
    shared=[path for path in UPSTREAM_SOURCES if path not in QUEUE_TIMING],
    changed=QUEUE_TIMING, added=TIMER_FILES)
WORKLOADS['queue-deadline'] = dict(
    VOICE, modes=('A', 'B'), shared=[*UPSTREAM_SOURCES, *TIMER_FILES],
    cases={'wait-burst': 54, 'wait-0-asr': 108, 'wait-500-chat': 108},
    iterations={'wait-0-asr': (2, 5), 'wait-500-chat': (2, 5)})
FIRST_SPEECH = dict(
    fixture='FirstSpeechTrial', warmup=48, samples=128,
    helpers=['ominicat-server/src/test/java/io/ominicat/server/RawWebSocketClient.java'],
    classes=['RawWebSocketClient.class', 'RawWebSocketClient$Message.class'])
SPEECH_TURN = BODY + 'SpeechTurn.java'
FIRST_SPEECH_SOURCES = [
    *[BODY + name + '.java' for name in ('ChatFactory', 'CompatibleClient', 'Options', 'SpeechPcm', 'ChatRequest',
                                        'ChatDelta', 'SseLines', 'PublisherInputStream', 'BodyDeadline', 'ResponseBudget')],
    *TIMER_FILES, SPEECH_QUEUE, CORE + 'PipelineSession.java', CORE + 'WorkerThreads.java',
    *[TRANSPORT + name + '.java' for name in ('WebSocketEndpoint', 'WebSocketWrites', 'DeadlineStage', 'FrameCodec', 'InboundFrames',
                                              'OutboundFrames', 'MediaOutput', 'JsonBytes', 'PlainText')]]
WORKLOADS['first-speech-off'] = dict(
    FIRST_SPEECH, cases={'burst': 7}, flags=['A'], shared=FIRST_SPEECH_SOURCES,
    changed=[SPEECH_FACTORY], added=[SPEECH_TURN])
WORKLOADS['first-speech'] = dict(
    FIRST_SPEECH, modes=('A', 'B'), shared=[*FIRST_SPEECH_SOURCES, SPEECH_FACTORY, SPEECH_TURN],
    cases=dict.fromkeys(('miss', 'burst', 'cost', 'tail-500', 'tail-cost', 'tail-5000'), 7),
    iterations=dict.fromkeys(('cost', 'tail-500', 'tail-cost', 'tail-5000'), (2, 5)))
STREAMING_EXAMPLE = 'config/voice-streaming.yaml'
WORKLOADS['streaming-example'] = dict(
    VOICE, modes=('A', 'B'), streaming_config=STREAMING_EXAMPLE,
    shared=[*UPSTREAM_SOURCES, *TIMER_FILES, SPEECH_TURN, STREAMING_EXAMPLE],
    cases={'example-burst': {'A': 5, 'B': 54}, 'example-paced-1s': {'A': 5, 'B': 54},
           'example-paced-5s': {'A': 5, 'B': 254}, 'example-delayed-5s': {'A': 5, 'B': 254},
           'example-pair-paced-5s': {'A': 10, 'B': 508}},
    iterations=dict.fromkeys(('example-paced-1s', 'example-paced-5s',
                              'example-delayed-5s', 'example-pair-paced-5s'), (2, 5)))
MIC_INGRESS = [BODY + 'TranscriptionFactory.java', SPEECH_QUEUE]
WORKLOADS['mic-socket'] = dict(
    VOICE, config=STREAMING_EXAMPLE, flags=['B'],
    shared=[path for path in WORKLOADS['streaming-example']['shared'] + [BODY + 'ProviderTimeout.java']
            if path not in MIC_INGRESS and path != VOICE['config']],
    changed=MIC_INGRESS, added=[],
    cases={'example-burst': 54, 'example-mic-100': 54, 'example-mic-500': 54})
WORKLOADS['mic-writes'] = dict(
    WORKLOADS['mic-socket'], fixture='MicrophoneTiming',
    helpers=[*VOICE['helpers'], PROBES + 'VoiceRoundTrip.java'],
    classes=[*VOICE['classes'], 'VoiceRoundTrip.class'],
    cases={'example-writes-500': 54, 'example-buffered-500': 54})
_TIMED_TURNS = WORKLOADS['turn-timing']
WORKLOADS['turn-decoding'] = dict(
    _TIMED_TURNS,
    shared=_TIMED_TURNS['shared'] + _TIMED_TURNS['changed']
           + [p for p in _TIMED_TURNS['added'] if p != TRANSPORT + 'InboundFrames.java']
           + [BODY + 'ProviderTimeout.java', CORE + 'FrameEnvelope.java'],
    changed=[TRANSPORT + 'InboundFrames.java'], added=[TRANSPORT + 'PlainTranscript.java'])
WORKLOADS['audio-socket'] = dict(
    WORKLOADS['mic-socket'],
    shared=[p for p in WORKLOADS['mic-socket']['shared'] if p != TRANSPORT + 'InlineMedia.java']
           + [*MIC_INGRESS, CORE + 'FrameEnvelope.java'],
    changed=[TRANSPORT + 'InlineMedia.java', TRANSPORT + 'PlainTranscript.java'],
    added=[TRANSPORT + 'PlainFields.java'])
WORKLOADS['audio-writes'] = dict(
    WORKLOADS['mic-writes'], shared=WORKLOADS['audio-socket']['shared'],
    changed=WORKLOADS['audio-socket']['changed'], added=WORKLOADS['audio-socket']['added'])
_SHORT = WORKLOADS['turn-decoding']
WORKLOADS['audio-turns'] = dict(
    _SHORT,
    shared=[p for p in _SHORT['shared'] if p != TRANSPORT + 'InlineMedia.java'] + _SHORT['changed'],
    changed=WORKLOADS['audio-socket']['changed'], added=WORKLOADS['audio-socket']['added'])
WORKLOADS['extra-turns'] = dict(
    WORKLOADS['audio-turns'], warmup=16384, samples=32768, iterations={},
    cases={'together-extra-long': 3, 'wait-extra-long': 3})
WORKLOADS['combined-turns'] = dict(
    _SHORT,
    shared=[p for p in _SHORT['shared'] if p not in (TRANSPORT + 'InlineMedia.java', CORE + 'PipelineSession.java')],
    changed=[*_SHORT['changed'], TRANSPORT + 'InlineMedia.java', CORE + 'PipelineSession.java'],
    added=_SHORT['added'] + WORKLOADS['audio-socket']['added'])
WORKLOADS['callback-reset'] = dict(
    fixture='CallbackReset', warmup=1024, samples=4096,
    helpers=['ominicat-server/src/test/java/io/ominicat/server/RawWebSocketClient.java'],
    classes=['RawWebSocketClient.class', 'RawWebSocketClient$Message.class', 'CallbackReset$1.class'],
    shared=[*[CORE + name + '.java' for name in ('Frame', 'Pipeline', 'WorkerThreads', 'SessionQueue',
                                                 'AsyncEmitter', 'AsyncProcessor', 'spi/PluginRegistry')],
            *[TRANSPORT + name + '.java' for name in ('WebSocketEndpoint', 'WebSocketWrites', 'SessionDeadline',
                                                      'DeadlineStage', 'FrameCodec', 'InboundFrames', 'OutboundFrames',
                                                      'PipelineAssembly', 'PlainText', 'ControlFrames')]],
    changed=[CORE + 'PipelineSession.java'], added=[CORE + 'CancellationActions.java'],
    cases=dict.fromkeys(('1-1', '256-1', '1024-1', '8192-1', '8193-1', '65536-1', '65536-256', '65536-0'), 2),
    iterations={'8192-1': (256, 1024), '8193-1': (256, 1024),
                '65536-1': (48, 192), '65536-256': (48, 192), '65536-0': (48, 192)})
_CALLBACKS = WORKLOADS['callback-reset']
WORKLOADS['action-recovery'] = dict(
    _CALLBACKS, shared=_CALLBACKS['shared'] + _CALLBACKS['changed']
                       + [CORE + 'SynchronousSink.java', CORE + 'SessionOptions.java'],
    changed=_CALLBACKS['added'], added=[],
    cases=dict.fromkeys(('1-1', '256-1', '256-1-rolling', '8192-1-rolling', '8193-1-rolling',
                         '65536-1', '65536-1-rolling'), 2),
    iterations={'8192-1-rolling': (256, 1024), '8193-1-rolling': (256, 1024),
                '65536-1': (48, 192), '65536-1-rolling': (48, 192)})
WORKLOADS['callback-base'] = dict(
    WORKLOADS['callback-reset'], shared=[CORE + 'AsyncEmitter.java', CORE + 'AsyncProcessor.java'],
    changed=[TRANSPORT + 'FrameCodec.java', *[CORE + name + '.java' for name in (
        'Frame', 'Pipeline', 'PipelineSession', 'WorkerThreads', 'spi/PluginRegistry', 'spi/ProcessorFactory',
        'EnvelopeProcessor', 'SynchronousSink')]],
    added=[CORE + 'SessionQueue.java', CORE + 'CancellationActions.java', CORE + 'spi/ConcurrentProcessorFactory.java',
           *[TRANSPORT + name + '.java' for name in ('WebSocketEndpoint', 'WebSocketWrites', 'SessionDeadline',
                                                     'DeadlineStage', 'InboundFrames', 'OutboundFrames', 'WriteDeadline',
                                                     'PipelineAssembly', 'PlainText', 'ControlFrames', 'ServerCapacity',
                                                     'ServerMetrics')]])
_MEDIA_CHANGED = [TRANSPORT + 'InlineMedia.java', TRANSPORT + 'InboundFrames.java']
WORKLOADS['media-delivery'] = dict(
    WORKLOADS['configured-long'],
    cases={'quiet': 1, 'voice': 1, 'image': 1, 'conversation': 3},
    shared=[p for p in _SHORT['shared'] + _SHORT['changed'] + _SHORT['added']
            if p not in _MEDIA_CHANGED] + [CORE + 'CancellationActions.java', TRANSPORT + 'PlainFields.java'],
    changed=_MEDIA_CHANGED, added=[])
WORKLOADS['evidence-reports'] = dict(
    fixture='ReportRoundTrip', warmup=512, samples=4096,
    helpers=['ominicat-server/src/test/java/io/ominicat/server/RawWebSocketClient.java'],
    classes=['RawWebSocketClient.class', 'RawWebSocketClient$Message.class'],
    cases=dict.fromkeys(('three', 'eight', 'absent', 'overlap', 'separate'), 2),
    iterations={'overlap': (256, 1024), 'separate': (256, 1024)},
    changed=[TRANSPORT + name + '.java' for name in ('BundledFrames', 'FrameCodec', 'ResultOutput')], added=[],
    shared=[TRANSPORT + name + '.java' for name in ('WebSocketEndpoint', 'WebSocketWrites', 'PipelineAssembly',
            'InboundFrames', 'OutboundFrames', 'PlainText', 'MediaOutput', 'MediaBytes', 'ControlFrames', 'JsonBytes')]
    + [CORE + name + '.java' for name in ('Frame', 'FrameEnvelope', 'Pipeline', 'PipelineSession', 'SessionQueue')]
    + [CONVERSATION + name + '.java' for name in ('EvaluationFrame', 'ConversationMetrics', 'Evidence', 'RuleResult',
        'ConversationEvaluatorFactory', 'ConversationEvaluatorProcessor', 'PolicyRules', 'ConversationWindow',
        'RollingEvaluation', 'flow/StepFlowProcessor')])
WORKLOADS['idle-tail'] = dict(WORKLOADS['drain-late'], warmup=512, samples=4096,
                              cases={'sixteen': 4}, flags=['drain-tail'])


def files(spec):
    common = [SERVER, TRANSPORT + 'OminiCatServer.java', TRANSPORT + 'RuntimeConfig.java',
              *spec['shared'], *spec.get('changed', [])]
    runtime = {'runtime': common} if 'modes' in spec else {'A': common, 'B': common + spec['added']}
    return {**runtime,
            'fixture': [PROBES + 'TransportTrial.java', PROBES + spec['fixture'] + '.java', *spec['helpers'],
                        'scripts/paired_transport.py', 'scripts/paired_workload.py']}


def hashes(base, spec):
    return {side: {name: sha((base if side == 'A' else ROOT) / name) for name in names}
            for side, names in files(spec).items()}


def collect(base, workload):
    spec = WORKLOADS[workload]
    data = dict(host=environment(), javaArgs=HEAP, workload=workload, hashes=hashes(base, spec), rows=[])
    with tempfile.TemporaryDirectory() as tmp:
        sources = [ROOT / name for name in files(spec)['fixture'] if name.endswith('.java')]
        subprocess.run(['javac', '--release', '17', '-cp', ROOT / SERVER, '-d', tmp, *sources], check=True)
        data['compiled'] = {p.name: sha(p) for p in sorted(Path(tmp).rglob('*.class'))}
        for case in spec['cases']:
            for block, side in schedule({'variants': variants(spec)}):
                root = base if side == 'A' and base is not None else ROOT
                jar = root / SERVER
                cp = os.pathsep.join([str(jar), tmp])
                cmd = ['java', *HEAP, '-cp', cp, 'io.ominicat.server.' + spec['fixture'], case,
                       *spec.get('flags', [])]
                if side == 'B':
                    cmd.extend(spec.get('candidate_args', []))
                if 'modes' in spec:
                    cmd.append(side)
                if 'config' in spec:
                    profile = spec['config']
                    if side == 'B':
                        profile = spec.get('streaming_config', profile)
                    cmd.append(str(root / profile))
                result = parse_json(case, subprocess.check_output(cmd, cwd=ROOT, text=True, timeout=120))
                data['rows'].append(dict(side=side, block=block, **result))
                print(case, block, side, round(result['complete']['totalNs'] / result['samples']), flush=True)
    if hashes(base, spec) != data['hashes']:
        raise ValueError('source or artifact changed during collection')
    return data


def positive(value):
    return type(value) is int and 0 < value < 2**63


def summarize(data):
    spec = WORKLOADS[data['workload']]
    if data['javaArgs'] != HEAP or 'version "17.' not in data['host']['jvm'][0]:
        raise ValueError('wrong runtime')
    classes = ['TransportTrial.class', 'TransportTrial$Exchange.class', spec['fixture'] + '.class', *spec['classes']]
    for actual, names in [(data['hashes'][k], v) for k, v in files(spec).items()] + [(data['compiled'], classes)]:
        if set(actual) != set(names) or any(not re.fullmatch('[0-9a-f]{64}', digest) for digest in actual.values()):
            raise ValueError('source or artifact set differs')
    if 'modes' not in spec and data['hashes']['A'][SERVER] == data['hashes']['B'][SERVER]:
        raise ValueError('server artifacts must differ')
    if 'modes' not in spec:
        for path in spec['shared']:
            if data['hashes']['A'][path] != data['hashes']['B'][path]:
                raise ValueError('the shared fixture changed between builds')
    order = [(case, block, side) for case in spec['cases'] for block, side in schedule({'variants': variants(spec)})]
    if [(r['scenario'], r['block'], r['side']) for r in data['rows']] != order:
        raise ValueError('missing, extra or reordered measurements')
    for row in data['rows']:
        case = row['scenario']
        replies = spec['cases'][case]
        if isinstance(replies, dict):
            replies = replies[row['side']]
        warmup, samples = spec.get('iterations', {}).get(case, (spec['warmup'], spec['samples']))
        if (row['responses'] != replies or row['samples'] != samples or row['warmup'] != warmup
                or not all(positive(row[k]) for k in ('allocatedBytes', 'cpuNs', 'coldNs'))):
            raise ValueError('wrong workload or counters')
        if spec.get('counters'):
            counts = row.get('counters')
            roles = {'clientNs', 'networkNs', 'workerNs'}
            if (not isinstance(counts, dict) or set(counts) != roles | {'compilationMs'}
                    or not all(positive(counts[name]) for name in roles)
                    or type(counts['compilationMs']) is not int or not 0 <= counts['compilationMs'] < 2**63):
                raise ValueError('invalid turn CPU counters')
        if spec['fixture'] == 'MicrophoneTiming':
            counts = row.get('counters')
            if (not isinstance(counts, dict) or set(counts) != {'sendNs', 'uploadNs'}
                    or any(not positive(t) or t > row['first']['totalNs'] for t in counts.values())):
                raise ValueError('invalid microphone timing')
        if 'spacing_ns' in spec:
            elapsed = row.get('elapsedNs')
            if (not positive(elapsed) or elapsed < row['complete']['totalNs']
                    or elapsed < (samples - 1) * spec['spacing_ns']):
                raise ValueError('invalid elapsed time for socket comparison')
        if 'period_ns' in spec:
            skipped = row.get('skippedSlots')
            if (type(skipped) is not int or skipped < 0
                    or row['elapsedNs'] < (samples - 1 + skipped) * spec['period_ns']):
                raise ValueError('invalid scheduled starts for socket comparison')
        for key in ('first', 'complete'):
            timing = row[key]
            if (not all(positive(timing[k]) for k in ('totalNs', 'p50Ns', 'p99Ns', 'maxNs'))
                    or not timing['p50Ns'] <= timing['p99Ns'] <= timing['maxNs'] <= timing['totalNs']
                    or timing['totalNs'] > timing['maxNs'] * row['samples']):
                raise ValueError('inconsistent timings')
        if (any(row['first'][key] > row['complete'][key] for key in row['first'])
                or (row['responses'] == 1 and row['first'] != row['complete'])):
            raise ValueError('first reply cannot be later than the complete exchange')
    for case in spec['cases']:
        for phase in ('first', 'complete'):
            def means(side):
                return [row[phase]['totalNs'] / row['samples'] for row in data['rows']
                        if (row['scenario'], row['side']) == (case, side)]

            a = means('A')
            for side in variants(spec)[1:]:
                b = means(side)
                ratios = [sum(a[i:i+2]) / sum(b[i:i+2]) for i in range(0, 6, 2)]
                print(case, phase, 'A/' + side, f'{statistics.mean(a):.1f} -> {statistics.mean(b):.1f} ns',
                      f'{statistics.mean(ratios):.2f}x [{min(ratios):.2f}, {max(ratios):.2f}]')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('file', type=Path)
    parser.add_argument('--base', type=Path, help='built baseline checkout')
    parser.add_argument('--collect', choices=WORKLOADS)
    args = parser.parse_args()
    if args.base and not args.collect:
        parser.error('--base only applies to collection')
    if args.collect:
        controlled = 'modes' in WORKLOADS[args.collect]
        if bool(args.base) == controlled or args.file.exists():
            parser.error('choose a new file and supply --base only for comparisons between two builds')
        raw = (json.dumps(collect(args.base.resolve() if args.base else None, args.collect), indent=2) + '\n').encode()
    else:
        raw = args.file.read_bytes()
    summarize(parse_json('transport', privacy_check('transport', raw)))
    if args.collect:
        with args.file.open('xb') as output:
            output.write(raw)


if __name__ == '__main__':
    main()
