// Render a bounded source on a real OfflineAudioContext. Hold all port
// messages until the worklet has processed the entire synthetic source.
(async () => {
  const result = document.getElementById('result');
  const check = (ok, reason) => { if (!ok) throw new Error(reason); };
  const rows = [];
  try {
    for (const rate of [44100, 48000]) {
      const maxSamples = rate * 15, length = rate * 17;
      const audio = new OfflineAudioContext(1, length, rate);
      const url = URL.createObjectURL(new Blob([window.micModule], {type: 'text/javascript'}));
      try { await audio.audioWorklet.addModule(url); } finally { URL.revokeObjectURL(url); }
      const input = audio.createBuffer(1, length, rate);
      const f = input.getChannelData(0);
      for (let i = 0; i < f.length; ++i) f[i] = (i % 256 - 128) / 128;
      const source = audio.createBufferSource(); source.buffer = input;
      const worklet = new AudioWorkletNode(audio, 'ominicat-capture', {processorOptions: {maxSamples, blockLimit: 4096}});
      source.connect(worklet); worklet.connect(audio.destination);
      source.start();
      await audio.startRendering();
      // The fixture posts a final marker when the processor requests retirement.
      let count = 0, blocks = 0;
      await new Promise((resolve, reject) => {
        worklet.port.onmessage = event => {
          try {
            const block = event.data;
            if (block === 'finished') { resolve(); return; }
            ++blocks;
            check(block instanceof Float32Array && block.length > 0 && block.length <= 4096, 'invalid block');
            for (const value of block) check(value === f[count++], 'changed or missing sample');
          } catch (error) { reject(error); }
        };
      });
      check(count === maxSamples, 'unbounded capture');
      worklet.port.close(); worklet.disconnect(); source.disconnect();
      rows.push({rate, length, count, blocks});
    }
    result.textContent = JSON.stringify(rows);
  } catch (error) { result.textContent = JSON.stringify({error: String(error)}); }
})().finally(() => fetch("/done"));
