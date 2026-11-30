// Real Lexical (npm "lexical" + "@lexical/rich-text"), bundled for the WhatsApp Web mock in the tests.
// WhatsApp Web's message box is a Lexical rich-text editor; Enter sends.
import { createEditor, $getRoot, $createParagraphNode, KEY_ENTER_COMMAND, COMMAND_PRIORITY_HIGH } from 'lexical';
import { registerRichText, HeadingNode, QuoteNode } from '@lexical/rich-text';

window.LexicalMock = {
  version: '__VERSION__',
  create: function (root, onChange, onEnter) {
    const editor = createEditor({ namespace: 'wa', nodes: [HeadingNode, QuoteNode], onError: function (e) { console.error(e); } });
    editor.setRootElement(root);
    registerRichText(editor);
    let last = '';
    editor.registerUpdateListener(function ({ editorState }) {
      const t = editorState.read(function () { return $getRoot().getTextContent(); });
      if (t !== last) { last = t; onChange(t); }
    });
    if (onEnter) editor.registerCommand(KEY_ENTER_COMMAND, function (ev) {
      if (ev && ev.shiftKey) return false;
      if (ev) ev.preventDefault();
      onEnter(); return true;
    }, COMMAND_PRIORITY_HIGH);
    return {
      editor: editor,
      get: function () { return editor.getEditorState().read(function () { return $getRoot().getTextContent(); }); },
      set: function (v) {
        editor.update(function () { const r = $getRoot(); r.clear(); const p = $createParagraphNode(); r.append(p); if (v) p.select(); }, { discrete: true });
      },
    };
  },
};
