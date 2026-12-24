// 웹페이지 안에서 실행되는 스크립트. 화면을 글로 바꾸고, 번호로 누르거나 입력함
// 앱에는 문자열로 넣으므로 고친 뒤 npm run build:page-script 실행 필요
// 특정 사이트나 신청서만을 위한 코드는 넣지 않음
(function () {
  // 같은 페이지에 다시 넣어도 마지막으로 읽은 화면의 번호를 유지
  if (window.__hedge) {
    return;
  }

  const MAX_URL = 2048;
  const MAX_TITLE = 200;
  const MAX_TEXT = 20000;
  const MAX_LABEL = 200;
  // 입력한 뒤 페이지가 화면을 고칠 시간
  const SETTLE_MS = 100;

  const LINK = '링크';
  const BUTTON = '버튼';
  const TEXT = '입력칸';
  const CHOICE = '선택';

  const EMPTY = '비어 있음';
  const CHECKED = '선택함';
  const UNCHECKED = '선택 안 함';
  const NO_NAME = '이름 없음';

  const SKIPPED_TAGS = new Set([
    'SCRIPT', 'STYLE', 'NOSCRIPT', 'TEMPLATE', 'SVG', 'CANVAS', 'VIDEO', 'AUDIO', 'OBJECT',
  ]);
  const BUTTON_INPUT_TYPES = new Set(['submit', 'button', 'image', 'reset']);
  const BUTTON_ROLES = new Set([
    'button', 'link', 'checkbox', 'switch', 'radio', 'tab', 'menuitem', 'option',
  ]);
  const CONTROLS = 'a[href], button, input, select, textarea';

  // 마지막으로 읽은 화면. 번호는 이 화면에서만 유효
  let screen = { commandId: null, url: null, items: [], shownCount: 0 };
  // '비밀번호 보기'로 종류가 바뀐 칸도 계속 비밀번호 칸으로 취급
  const passwordFields = new WeakSet();

  class CommandError extends Error {
    constructor(errorCode) {
      super(errorCode);
      this.errorCode = errorCode;
    }
  }

  // ───── 명령 실행 ─────

  // 공통 계약(docs/contracts/02-browser.md)의 명령 하나를 받아 결과 하나를 반환
  // CLICK은 페이지가 넘어가면 스크립트가 사라지므로 screen 없이 답하고, 앱이 이어서 READ를 부름
  async function executeCommand(command) {
    // 허용한 사이트가 아니면 아무것도 실행하지 않고 화면도 넘기지 않음
    if (command.siteOrigin !== location.origin) {
      return { status: 'FAILED', errorCode: 'SITE_NOT_ALLOWED', screen: null };
    }
    try {
      switch (command.type) {
        case 'READ':
          break;
        case 'CLICK':
          click(findItem(command, [LINK, BUTTON]), command);
          return { status: 'DONE', errorCode: null, screen: null };
        case 'INPUT':
          input(findInput(command), command.value);
          await settle();
          break;
        case 'SCROLL':
          window.scrollBy(0, window.innerHeight * (command.direction === 'UP' ? -0.9 : 0.9));
          await settle();
          break;
        default:
          throw new Error(`스크립트가 처리하지 않는 명령: ${command.type}`);
      }
      return { status: 'DONE', errorCode: null, screen: read(command.commandId) };
    } catch (error) {
      if (error instanceof CommandError) {
        return { status: 'FAILED', errorCode: error.errorCode, screen: captureSafely() };
      }
      // 예상하지 못한 오류. 쓰기는 어디까지 실행됐는지 알 수 없으므로 다시 실행하지 않게 함
      const errorCode = isWriteCommand(command) ? 'RESULT_UNKNOWN' : 'PAGE_LOAD_FAILED';
      return { status: 'FAILED', errorCode, screen: null };
    }
  }

  // 입력과 제출은 isWrite가 false로 잘못 와도 쓰기로 봄. 읽기 실패로 답하면 다시 실행되어 두 번 제출될 수 있음
  function isWriteCommand({ type, isWrite, expectedTarget, expectedValues }) {
    return isWrite !== false || type === 'INPUT' || Boolean(expectedTarget || expectedValues);
  }

  // 실패한 뒤의 화면. 참고용이라 여기 적힌 번호로는 명령을 받지 않음
  function captureSafely() {
    try {
      return capture().page;
    } catch {
      return null;
    }
  }

  function findItem(command, kinds) {
    if (
      screen.commandId === null ||
      command.screenCommandId !== screen.commandId ||
      hasScreenChanged()
    ) {
      throw new CommandError('SCREEN_CHANGED');
    }
    const item = screen.items[command.elementNo - 1];
    // 글이 잘려 번호가 보이지 않은 항목은 없는 번호와 같음
    if (!item || command.elementNo > screen.shownCount || !kinds.includes(item.kind)) {
      throw new CommandError('ELEMENT_NOT_FOUND');
    }
    return item;
  }

  // 마지막으로 읽은 뒤 주소, 항목(번호, 종류, 이름), 제출 대상이 바뀌었는지. 값만 바뀐 것은 제외
  function hasScreenChanged() {
    const { items } = capture();
    return (
      location.href !== screen.url ||
      items.length !== screen.items.length ||
      items.some((item, index) => {
        const before = screen.items[index];
        return (
          // 이름이 같은 항목끼리 자리를 바꾼 것도 알아채도록 같은 요소인지 확인
          item.element !== before.element ||
          item.kind !== before.kind ||
          item.label !== before.label ||
          !isSameTarget(item.target, before.target)
        );
      })
    );
  }

  function isSameTarget(a, b) {
    if (!a || !b) {
      return !a && !b;
    }
    return (
      a.actionUrl === b.actionUrl && a.method === b.method && a.contextLabel === b.contextLabel
    );
  }

  // 번호는 맞아도 이름이 다르면 승인받은 칸이 아닐 수 있어 입력하지 않음
  function findInput(command) {
    const item = findItem(command, [TEXT, CHOICE]);
    if (item.label !== command.label) {
      throw new CommandError('SCREEN_CHANGED');
    }
    return item;
  }

  function click(item, command) {
    const { expectedTarget, expectedValues } = command;
    item.element.scrollIntoView?.({ block: 'center' });
    // 비교와 누르기 사이에 페이지가 값을 바꿀 틈이 없도록 바로 이어서 실행
    verifyTarget(item, expectedTarget);
    // 읽기로 누를 수 있는 것은 링크뿐. 버튼은 무엇을 바꿀지 알 수 없어 승인받은 쓰기로만 누름
    if (item.kind !== LINK && !isWriteCommand(command)) {
      throw new CommandError('ELEMENT_NOT_FOUND');
    }
    verifyBeforeSubmit(item.element, expectedValues);
    item.element.click();
  }

  // 제출 버튼은 승인한 제출 대상과 같을 때만 통과. 승인한 대상이 오지 않았거나 확인할 수 없어도 막음
  function verifyTarget({ element, target }, expectedTarget) {
    if (!expectedTarget && !isSubmitButton(element)) {
      return;
    }
    if (!expectedTarget || !target || !isSameTarget(target, expectedTarget)) {
      throw new CommandError('SCREEN_CHANGED');
    }
  }

  function isSubmitButton(element) {
    return Boolean(element.form) && (element.type === 'submit' || element.type === 'image');
  }

  // 화면의 값이 승인한 값과 모두 같고, 승인하지 않은 칸은 비어 있어야 통과
  function verifyBeforeSubmit(button, expectedValues) {
    const form = button.form ?? null;
    // 제출 버튼인데 승인한 값이 오지 않았으면 승인한 칸이 없는 것으로 보고 확인
    if (!expectedValues && !isSubmitButton(button)) {
      return;
    }

    // form 없이 만든 페이지는 무엇이 제출되는지 알 수 없어 화면의 모든 칸을 확인
    const fields = fieldsOf(form);
    const approved = new Set();
    for (const { elementNo, label, value } of expectedValues ?? []) {
      const element = screen.items[elementNo - 1]?.element;
      const field = fields.find((candidate) => candidate.element === element);
      if (
        !field ||
        isSecret(element) ||
        field.label !== label ||
        typeof value !== 'string' ||
        valueOf(field) !== normalizeLines(value) ||
        isAmbiguous(field, value)
      ) {
        throw new CommandError('VALUE_MISMATCH');
      }
      approved.add(element);
    }
    if (fields.some((field) => !approved.has(field.element) && hasValue(field))) {
      throw new CommandError('VALUE_MISMATCH');
    }
  }

  // 글자가 같은 선택지가 여럿이면 어느 것을 승인했는지 알 수 없음
  function isAmbiguous(field, value) {
    return (
      field.kind === CHOICE &&
      field.element.type !== 'checkbox' &&
      optionsOf(field).filter((option) => option.text === value).length > 1
    );
  }

  // 함께 제출되는 칸. 화면에 보이지 않는 칸도 포함하고, 제출되지 않는 비활성 칸은 뺌
  // type=hidden은 사이트가 스스로 넣는 값이라 확인할 수 없어 뺌
  function fieldsOf(form) {
    const elements = form ? form.elements : document.querySelectorAll('input, select, textarea');
    const fields = new Map();
    for (const element of elements) {
      const isField =
        element.matches('input, select, textarea') &&
        element.type !== 'hidden' &&
        !BUTTON_INPUT_TYPES.has(element.type);
      if (isField) {
        const item = toItem(element);
        if (!isDisabled(item)) {
          fields.set(item.element, item);
        }
      }
    }
    return Array.from(fields.values());
  }

  // 비밀번호나 카드 정보 칸은 내용을 꺼내지 않고 비어 있는지만 확인
  function hasValue(field) {
    return field.element.type === 'checkbox' ? field.element.checked : valueOf(field) !== '';
  }

  function input(item, value) {
    const { element } = item;
    if (isSecret(element)) {
      throw new CommandError('ELEMENT_NOT_FOUND');
    }
    if (typeof value !== 'string' || element.readOnly) {
      throw new CommandError('VALUE_MISMATCH');
    }
    element.scrollIntoView?.({ block: 'center' });

    if (element.type === 'checkbox') {
      if (value !== CHECKED && value !== UNCHECKED) {
        throw new CommandError('VALUE_MISMATCH');
      }
      if (element.checked !== (value === CHECKED)) {
        element.click();
      }
    } else if (item.kind === CHOICE) {
      const matches = optionsOf(item).filter((candidate) => candidate.text === value);
      // 글자가 같은 선택지가 여럿이면 어느 것을 승인했는지 알 수 없음
      if (matches.length !== 1) {
        throw new CommandError('VALUE_MISMATCH');
      }
      const [option] = matches;
      if (element.type === 'radio') {
        if (!option.element.checked) {
          option.element.click();
        }
      } else {
        element.value = option.element.value;
        option.element.selected = true;
        notifyChanged(element);
      }
    } else {
      // maxlength는 사람이 칠 때만 적용되므로 직접 확인
      if (element.maxLength >= 0 && value.length > element.maxLength) {
        throw new CommandError('VALUE_MISMATCH');
      }
      typeText(element, value);
    }

    // 넣은 값을 페이지가 바꾸거나 거절한 경우
    if (valueOf(item) !== normalizeLines(value)) {
      throw new CommandError('VALUE_MISMATCH');
    }
  }

  // React처럼 value를 가로채는 페이지도 알아채도록 원래 setter로 넣음
  function typeText(element, value) {
    const prototype =
      element.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
    const { set } = Object.getOwnPropertyDescriptor(prototype, 'value');
    const before = element.value;
    element.focus();
    set.call(element, value);
    // 날짜나 숫자 칸처럼 브라우저가 받지 않는 값이면 페이지가 알아채기 전에 되돌림
    if (normalizeLines(element.value) !== normalizeLines(value)) {
      set.call(element, before);
      throw new CommandError('VALUE_MISMATCH');
    }
    notifyChanged(element);
    element.blur();
  }

  function notifyChanged(element) {
    element.dispatchEvent(new Event('input', { bubbles: true }));
    element.dispatchEvent(new Event('change', { bubbles: true }));
  }

  function settle() {
    return new Promise((resolve) => setTimeout(resolve, SETTLE_MS));
  }

  // ───── 화면 읽기 ─────

  function read(commandId) {
    const { items, page } = capture();
    screen = { commandId, url: location.href, items, shownCount: page.items.length };
    return page;
  }

  function capture() {
    const items = [];
    const submissionTargets = [];
    const seen = new Set();
    const lines = [];
    let line = '';
    let hasPasswordField = false;

    function breakLine() {
      const text = clean(line);
      if (text) {
        lines.push(text);
      }
      line = '';
    }

    function addLine(text) {
      breakLine();
      lines.push(text);
    }

    function addControl(element) {
      const item = toItem(element);
      if (seen.has(item.element)) {
        return;
      }
      seen.add(item.element);

      if (isPassword(item.element)) {
        hasPasswordField = true;
        addLine(`${item.label} 입력칸 (비밀번호 칸이라 읽거나 입력하지 않음)`);
      } else if (isSecret(item.element)) {
        addLine(`${item.label} ${item.kind} (인증번호나 카드 정보 칸이라 읽거나 입력하지 않음)`);
      } else if (item.element.type === 'file') {
        addLine(`${item.label} 파일 칸 (지원하지 않음)`);
      } else if (isDisabled(item)) {
        addLine(`${describe(item)} (지금은 사용할 수 없음)`);
      } else {
        const target = submissionTargetOf(item.element);
        items.push({ ...item, target });
        if (target) {
          submissionTargets.push({ elementNo: items.length, ...target });
        }
        // 모델이 승인받을 제출 대상을 화면에서 그대로 옮겨 적을 수 있게 함께 적음
        const targetText = target ? ` (제출 대상: ${target.contextLabel})` : '';
        const requiredText = isRequired(item) ? ' (필수)' : '';
        addLine(`[${items.length}] ${describe(item)}${targetText}${requiredText}`);
      }
    }

    // labelText: 항목 이름으로 이미 적는 글이면 true. 같은 글을 두 번 적지 않음
    function walk(node, labelText) {
      if (node.nodeType === Node.TEXT_NODE) {
        if (!labelText && getComputedStyle(node.parentElement).visibility === 'visible') {
          line += node.data;
        }
        return;
      }
      if (node.nodeType !== Node.ELEMENT_NODE || SKIPPED_TAGS.has(node.tagName.toUpperCase())) {
        return;
      }

      const style = getComputedStyle(node);
      if (style.display === 'none') {
        return;
      }
      if (node.tagName === 'BR') {
        breakLine();
        return;
      }
      if (node.tagName === 'IFRAME') {
        addLine('(안에 들어 있는 다른 페이지는 읽지 않음)');
        return;
      }
      if (isControl(node)) {
        if (style.visibility === 'visible') {
          addControl(node);
        }
        return;
      }
      if (node.tagName === 'IMG') {
        line += ` ${node.alt} `;
        return;
      }

      if (node.tagName === 'LABEL' && node.control) {
        const { control } = node;
        // 체크박스와 라디오는 원래 칸을 숨기고 label만 꾸며 보여 주는 페이지가 많음
        if (isToggle(control) && !isShown(control)) {
          addControl(control);
        }
        labelText = labelText || isToggle(control) || isShown(control);
      }

      const isBlock = !/^(inline|contents|table-cell)/.test(style.display);
      if (isBlock) {
        breakLine();
      }
      for (const child of node.childNodes) {
        // 접힌 details에서는 제목만 보임
        if (node.tagName === 'DETAILS' && !node.open && child.tagName !== 'SUMMARY') {
          continue;
        }
        walk(child, labelText);
      }
      if (isBlock) {
        breakLine();
      } else if (style.display === 'table-cell') {
        line += ' ';
      }
    }

    walk(document.body, false);
    breakLine();

    const fullText = lines.join('\n');
    const text = truncate(fullText);
    // 글이 잘려 번호가 보이지 않는 항목은 목록에서도 뺌
    const shownCount = (text.match(/^\[\d+\] /gm) ?? []).length;
    const page = {
      url: location.href.slice(0, MAX_URL),
      title: document.title.slice(0, MAX_TITLE) || null,
      text,
      truncated: fullText.length > MAX_TEXT,
      hasPasswordField,
      items: items
        .slice(0, shownCount)
        .map(({ kind, label }, index) => ({ elementNo: index + 1, kind, label })),
      submissionTargets: submissionTargets.filter(({ elementNo }) => elementNo <= shownCount),
    };
    return { items, page };
  }

  // 번호가 중간에서 끊기지 않도록 줄 단위로 자름. 한 줄이 한도보다 길면 그 줄만 글자 단위로 자름
  function truncate(text) {
    if (text.length <= MAX_TEXT) {
      return text;
    }
    const lineBreak = text.lastIndexOf('\n', MAX_TEXT);
    const [cutLine] = text.slice(lineBreak + 1).split('\n', 1);
    if (cutLine.length <= MAX_TEXT) {
      return text.slice(0, lineBreak);
    }
    // 반쪽만 남은 이모지나 항목 번호는 뺌
    return text
      .slice(0, MAX_TEXT)
      .replace(/[\uD800-\uDBFF]$/, '')
      .replace(/\n(\[\d*\]?)?$/, '');
  }

  // ───── 제출 대상 ─────

  // 누르면 폼을 제출하는 버튼의 전송 주소, 방식, 화면에 표시된 대상. 제출 버튼이 아니거나 알 수 없으면 null
  function submissionTargetOf(button) {
    if (!isSubmitButton(button)) {
      return null;
    }
    const { form } = button;
    const contextLabel = contextLabelOf(form);
    if (!contextLabel) {
      return null;
    }
    // form.action은 이름이 action인 입력칸이 있으면 그 칸을 가리키므로 속성을 직접 읽음
    const action = button.getAttribute('formaction') || form.getAttribute('action');
    const method = button.getAttribute('formmethod') || form.getAttribute('method') || 'GET';
    try {
      return {
        actionUrl: action ? new URL(action, document.baseURI).href : location.href,
        method: method.toUpperCase(),
        contextLabel,
      };
    } catch {
      return null;
    }
  }

  // 폼의 이름, 폼 바로 앞의 제목 순서로 처음 나오는 것. 페이지 제목만으로는 대상을 구분할 수 없어 쓰지 않음
  function contextLabelOf(form) {
    const heading = Array.from(document.querySelectorAll('h1, h2, h3, h4, h5, h6'))
      .filter(
        (candidate) =>
          candidate.compareDocumentPosition(form) === Node.DOCUMENT_POSITION_FOLLOWING &&
          isShown(candidate) &&
          textOf(candidate),
      )
      .pop();
    return shorten(ariaLabel(form) || (heading ? textOf(heading) : ''));
  }

  function describe(item) {
    const name = `${item.label} ${item.kind}`;
    if (item.kind === LINK || item.kind === BUTTON) {
      return name;
    }
    const state = `${name}: ${clean(valueOf(item)) || EMPTY}`;
    if (item.element.type === 'checkbox') {
      return `${state} (고를 수 있는 값: ${CHECKED} | ${UNCHECKED})`;
    }
    if (item.kind === CHOICE) {
      return `${state} (고를 수 있는 값: ${optionsOf(item).map((option) => option.text).join(' | ')})`;
    }
    return item.element.readOnly ? `${state} (바꿀 수 없음)` : state;
  }

  // ───── 항목 ─────

  function isControl(element) {
    if (element.tagName === 'INPUT') {
      return element.type !== 'hidden';
    }
    if (element.matches('a[href], button, select, textarea, summary')) {
      return true;
    }
    // 버튼처럼 만든 요소. 안에 진짜 항목이 있으면 그 항목을 대신 적음
    return (
      element !== document.body &&
      (BUTTON_ROLES.has(element.getAttribute('role')) || element.hasAttribute('onclick')) &&
      !element.querySelector(CONTROLS)
    );
  }

  // 라디오는 묶음 전체가 항목 하나
  function toItem(element) {
    if (element.type === 'radio' && element.tagName === 'INPUT') {
      const radios = radioGroup(element);
      return { kind: CHOICE, element: radios[0], label: radioGroupLabel(radios) };
    }
    return { kind: kindOf(element), element, label: labelOf(element) };
  }

  function kindOf(element) {
    switch (element.tagName) {
      case 'A':
        return isPlainLink(element) ? LINK : BUTTON;
      case 'SELECT':
        return CHOICE;
      case 'TEXTAREA':
        return TEXT;
      case 'INPUT':
        if (element.type === 'checkbox') {
          return CHOICE;
        }
        return BUTTON_INPUT_TYPES.has(element.type) ? BUTTON : TEXT;
      default:
        return BUTTON;
    }
  }

  // 다른 주소로 이동하는 것이 분명한 링크만 '링크'. 불명확하면 '버튼'으로 적어 쓰기로 처리되게 함
  function isPlainLink(element) {
    const role = element.getAttribute('role');
    return (
      /^https?:$/.test(element.protocol) &&
      !element.getAttribute('href').trim().startsWith('#') &&
      !element.hasAttribute('onclick') &&
      (role === 'link' || !BUTTON_ROLES.has(role))
    );
  }

  function isToggle(element) {
    return element.type === 'checkbox' || element.type === 'radio';
  }

  function isPassword(element) {
    if (element.type === 'password') {
      passwordFields.add(element);
    }
    return passwordFields.has(element) || /password/i.test(element.getAttribute('autocomplete') ?? '');
  }

  // 비밀번호처럼 내용을 읽거나 입력하지 않는 칸. 인증번호와 카드 정보도 포함
  function isSecret(element) {
    return (
      isPassword(element) ||
      /(^|\s)(one-time-code|cc-)/i.test(element.getAttribute('autocomplete') ?? '')
    );
  }

  function isRequired({ element }) {
    if (element.readOnly) {
      return false;
    }
    const candidates =
      element.type === 'radio'
        ? [...radioGroup(element), element.closest('[role=radiogroup]')]
        : [element];
    return candidates.some(
      (candidate) => candidate?.required || candidate?.getAttribute('aria-required') === 'true',
    );
  }

  function isDisabled(item) {
    return item.element.type === 'radio'
      ? optionsOf(item).length === 0
      : item.element.matches(':disabled');
  }

  function isShown(element) {
    for (let current = element; current; current = current.parentElement) {
      if (getComputedStyle(current).display === 'none') {
        return false;
      }
    }
    return getComputedStyle(element).visibility === 'visible';
  }

  function radioGroup(radio) {
    if (!radio.name) {
      return [radio];
    }
    const candidates = radio.form ? radio.form.elements : document.querySelectorAll('input');
    return Array.from(candidates).filter(
      (other) => other.type === 'radio' && other.name === radio.name && other.form === radio.form,
    );
  }

  // 지금 고를 수 있는 값. 비어 있는 안내 항목("골라 주세요")은 뺌
  function optionsOf(item) {
    if (item.element.type === 'radio') {
      return radioGroup(item.element)
        .filter((radio) => !radio.matches(':disabled'))
        .map((radio) => ({ element: radio, text: radioText(radio) }));
    }
    return Array.from(item.element.options)
      .filter((option) => !option.disabled && !isPlaceholder(option))
      .map((option) => ({ element: option, text: clean(option.text) }));
  }

  function isPlaceholder(option) {
    return option.value === '' && option.index === 0;
  }

  // 화면에 지금 들어 있는 값. 비어 있으면 빈 문자열
  function valueOf(item) {
    const { element } = item;
    if (element.type === 'checkbox') {
      return element.checked ? CHECKED : UNCHECKED;
    }
    if (element.type === 'radio') {
      const selected = radioGroup(element).find((radio) => radio.checked);
      return selected ? radioText(selected) : '';
    }
    if (element.tagName === 'SELECT') {
      return Array.from(element.selectedOptions)
        .filter((option) => !isPlaceholder(option))
        .map((option) => clean(option.text))
        .join(', ');
    }
    return normalizeLines(element.value);
  }

  function radioText(radio) {
    return ownLabel(radio) || clean(radio.value);
  }

  function radioGroupLabel(radios) {
    const group = radios[0].closest('fieldset, [role=radiogroup]');
    if (group && radios.every((radio) => group.contains(radio))) {
      const legend = group.querySelector(':scope > legend');
      const label = ariaLabel(group) || (legend && textOf(legend));
      if (label) {
        return shorten(label);
      }
    }
    return shorten(clean(radios[0].name)) || NO_NAME;
  }

  function labelOf(element) {
    const isButton = kindOf(element) === BUTTON || kindOf(element) === LINK;
    const isInput = element.tagName === 'INPUT';
    return (
      shorten(
        ownLabel(element) ||
          (isButton && (isInput ? clean(element.alt || element.value) : textOf(element))) ||
          clean(element.getAttribute('placeholder') ?? '') ||
          clean(element.title) ||
          clean(element.getAttribute('name') ?? ''),
      ) || NO_NAME
    );
  }

  function ownLabel(element) {
    return (
      ariaLabel(element) || clean(Array.from(element.labels ?? [], (label) => textOf(label)).join(' '))
    );
  }

  function ariaLabel(element) {
    const ids = (element.getAttribute('aria-labelledby') ?? '').split(/\s+/).filter(Boolean);
    const labelledBy = ids
      .map((id) => document.getElementById(id))
      .filter(Boolean)
      .map(textOf)
      .join(' ');
    return clean(labelledBy) || clean(element.getAttribute('aria-label') ?? '');
  }

  // 요소 안의 보이는 글. 안에 든 다른 항목의 글은 뺌
  function textOf(root) {
    function collect(node) {
      if (node.nodeType === Node.TEXT_NODE) {
        return node.data;
      }
      if (node.nodeType !== Node.ELEMENT_NODE || SKIPPED_TAGS.has(node.tagName.toUpperCase())) {
        return '';
      }
      if (node !== root) {
        const { display } = getComputedStyle(node);
        if (display === 'none' || node.matches('button, input, select, textarea')) {
          return '';
        }
        if (node.tagName === 'IMG') {
          return ` ${node.alt} `;
        }
        if (node.tagName === 'BR' || !display.startsWith('inline')) {
          return ` ${Array.from(node.childNodes, collect).join('')} `;
        }
      }
      return Array.from(node.childNodes, collect).join('');
    }
    return clean(collect(root));
  }

  // 페이지의 글이 항목 번호처럼 보이지 않도록 [1]을 (1)로 바꿈
  function clean(text) {
    return text.replace(/\s+/g, ' ').trim().replace(/\[(\d+)\]/g, '($1)');
  }

  function shorten(text) {
    return text.slice(0, MAX_LABEL);
  }

  function normalizeLines(text) {
    return text.replace(/\r\n?/g, '\n');
  }

  window.__hedge = { executeCommand };
})();
