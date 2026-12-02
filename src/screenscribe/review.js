const byId = id => document.getElementById(id);
const api = '/api/history/' + encodeURIComponent(location.pathname.split('/').pop());
const editor = byId('editor');
const editText = byId('edit-text');
const editStatus = byId('edit-status');
let entry, lines, selected;

function element(tag, text = '') {
  const result = document.createElement(tag);
  result.textContent = text;
  return result;
}

function source(line) {
  const stamp = lines[line].match(/^\[([\d:]+)\]/)?.[1];
  const link = element('a', stamp || 'Реплика ' + (line + 1));
  link.className = 'stamp';
  link.href = '#line-' + line;
  return link;
}

function render() {
  byId('title').textContent = entry.title;
  const summary = entry.summary.map(note => {
    const item = element('li');
    item.append(source(note.line), ' ' + note.text);
    return item;
  });
  byId('summary').replaceChildren(...(summary.length ? summary : [element('li', 'В записи нет текста для сводки.')]));
  const tasks = entry.tasks.flatMap(task => {
    const taskTitle = element('dt');
    taskTitle.append(source(task.line), ' ' + task.text);
    const details = 'Исполнитель — ' + (task.assignee || 'не указан') + ' · Срок — ' + (task.due || 'не указан');
    return [taskTitle, element('dd', details)];
  });
  byId('tasks').replaceChildren(...(tasks.length ? tasks : [element('dt', 'Явных поручений не найдено.')]));
  const speech = document.createDocumentFragment();
  lines.forEach((line, index) => {
    if (!line.slice(entry.prefixes[index].length).trim()) return;
    const item = element('li');
    item.id = 'line-' + index;
    const button = element('button', 'Править');
    button.dataset.line = index;
    button.setAttribute('aria-label', 'Править реплику ' + (index + 1));
    item.append(element('span', line), button);
    speech.append(item);
  });
  byId('speech').replaceChildren(speech);
  byId('review').hidden = false;
}

async function load() {
  const response = await fetch(api, {cache: 'no-store'});
  if (!response.ok) throw new Error('Не удалось загрузить расшифровку (' + response.status + ').');
  entry = await response.json();
  lines = entry.transcript.split('\n');
  render();
}

byId('speech').addEventListener('click', event => {
  const button = event.target.closest('button[data-line]');
  if (!button) return;
  const index = Number(button.dataset.line);
  selected = {line: index, expected: lines[index]};
  const prefix = entry.prefixes[index];
  byId('edit-label').textContent = prefix.trim() || 'Текст реплики';
  editText.value = selected.expected.slice(prefix.length);
  editStatus.textContent = '';
  editor.showModal();
  editText.focus();
});
byId('cancel').onclick = () => editor.close();
editor.addEventListener('cancel', event => { if (byId('save').disabled) event.preventDefault(); });
byId('edit-form').onsubmit = async event => {
  event.preventDefault();
  const save = byId('save');
  save.disabled = byId('cancel').disabled = true;
  editStatus.textContent = '';
  try {
    const response = await fetch(api + '/line', {
      method: 'PUT',
      headers: {'Content-Type': 'application/json', 'X-Screenscribe': '1'},
      body: JSON.stringify({...selected, text: editText.value}),
    });
    if (response.status === 409) throw new Error('Реплика уже изменилась. Скопируйте свой текст и обновите страницу.');
    if (response.status === 400) throw new Error('Введите текст в одну строку.');
    if (!response.ok) throw new Error('Сохранить правку не удалось (' + response.status + ').');
    editor.close();
    byId('status').textContent = 'Правка сохранена.';
    await load().catch(() => { byId('status').textContent = 'Правка сохранена. Обновите страницу для просмотра.'; });
  } catch (error) {
    editStatus.textContent = error.message;
  } finally {
    save.disabled = byId('cancel').disabled = false;
  }
};

byId('download').onclick = () => {
  const url = URL.createObjectURL(new Blob([entry.transcript], {type: 'text/plain;charset=utf-8'}));
  const link = element('a');
  link.href = url;
  link.download = entry.title + '.txt';
  link.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
};

load().then(() => { byId('status').textContent = ''; })
  .catch(error => { byId('status').textContent = error.message; });
