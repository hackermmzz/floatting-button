(() => {
  const clock = document.querySelector('#clock');
  const date = document.querySelector('#date');
  const state = document.querySelector('#js-state');
  const counter = document.querySelector('#counter');
  const countText = counter.querySelector('span');
  const rootState = document.querySelector('#root-state');
  const rootOutput = document.querySelector('#root-output');
  const rootButton = document.querySelector('#root-test');
  const bashButton = document.querySelector('#bash-test');
  let count = 0;

  const renderTime = () => {
    const now = new Date();
    clock.textContent = now.toLocaleTimeString('zh-CN', { hour12: false });
    date.textContent = now.toLocaleDateString('zh-CN', {
      year: 'numeric', month: 'long', day: 'numeric', weekday: 'short'
    });
  };

  counter.addEventListener('click', () => {
    count += 1;
    countText.textContent = String(count);
  });

  const runRoot = async (command, label) => {
    rootState.textContent = '执行中';
    rootState.classList.add('muted');
    rootOutput.textContent = `${label}\n$ ${command}`;
    rootButton.disabled = true;
    bashButton.disabled = true;
    try {
      const result = await window.root.exec(command);
      const chunks = [
        `${label} · exit ${result.exitCode} · ${result.durationMs}ms`,
        result.stdout.trim(),
        result.stderr.trim() ? `stderr:\n${result.stderr.trim()}` : ''
      ].filter(Boolean);
      rootOutput.textContent = chunks.join('\n');
      rootState.textContent = result.exitCode === 0 ? '运行正常' : `退出 ${result.exitCode}`;
      rootState.classList.toggle('muted', result.exitCode !== 0);
      console.log(`root-result exit=${result.exitCode} duration=${result.durationMs}ms`);
    } catch (error) {
      rootState.textContent = '执行失败';
      rootState.classList.add('muted');
      rootOutput.textContent = `${label}\n${error.message}`;
      console.log(`root-error ${error.message}`);
    } finally {
      rootButton.disabled = false;
      bashButton.disabled = false;
    }
  };

  rootButton.addEventListener('click', () => runRoot('id', 'Root id'));
  bashButton.addEventListener('click', () => runRoot(
    'printf "BASH_OK\\n"; id; printf "bash=%s\\n" "$BASH_VERSION"',
    'Termux Bash'
  ));

  state.textContent = '运行正常';
  renderTime();
  setInterval(renderTime, 1000);
  runRoot('id', 'Root Bridge 自动检测');
})();
