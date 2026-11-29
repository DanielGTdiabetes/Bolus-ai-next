// Structure-only view of the MyFitnessPal diary page (ADR 0032, "Página real saneada").
//
// It is evaluated once in a page the owner's own session already loaded, with the owner present. It only reads the
// DOM: no request, no cookie, no storage, no click. What it returns carries the shape of the page and none of its
// content:
//
// - only the subtree of the table(s) that hold `tr.meal_header`, the chain of their ancestors (tag, class, id) and
//   every `input#date_selector`;
// - of each element: its tag, the values of `class`, `id`, `type`, `name`, `colspan` and `rowspan` with every digit
//   replaced by `9`, and the bare NAME of any other attribute (never its value: no address, no token, no identifier);
// - text: in rows that carry a `class` (headers, totals, template labels) the letters stay and every digit becomes
//   `9`; everywhere else (food rows) every letter becomes `a` and every digit `9`, so only length and punctuation
//   remain;
// - nothing of `script`, `style`, `noscript`, `iframe`, `svg`, `template` or comments;
// - the address as three facts (path is the diary path, language prefix, whether it carries `date=`), the document
//   language and the title with every letter and digit masked.
//
// The fixture is then written by hand from this shape with synthetic foods and values.
(function () {
  var MAX = 300000;
  var KEEP = { 'class': 1, id: 1, type: 1, name: 1, colspan: 1, rowspan: 1 };
  var OPAQUE = { SCRIPT: 1, STYLE: 1, NOSCRIPT: 1, IFRAME: 1, SVG: 1, TEMPLATE: 1 };
  function digits(s) { return String(s).replace(/\p{N}/gu, '9'); }
  function all(s) { return digits(String(s).replace(/\p{L}/gu, 'a')); }
  function esc(s) {
    return String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
  }
  function open(el) {
    var out = '<' + el.tagName.toLowerCase();
    for (var i = 0; i < el.attributes.length; i++) {
      var name = el.attributes[i].name.toLowerCase();
      if (!/^[a-z][a-z0-9_:-]{0,40}$/.test(name)) { out += ' x-attribute=""'; continue; }
      if (KEEP[name]) out += ' ' + name + '="' + esc(digits(el.attributes[i].value)) + '"';
      else if (name === 'value' && el.id === 'date_selector') out += ' value="' + esc(digits(el.attributes[i].value)) + '"';
      else out += ' ' + name + '=""';
    }
    return out + '>';
  }
  function inClassRow(node) {
    for (var el = node.parentNode; el && el.nodeType === 1; el = el.parentNode) {
      if (el.tagName === 'TR') return el.hasAttribute('class');
    }
    return false;
  }
  function walk(node, out) {
    if (node.nodeType === 3) {
      var text = node.nodeValue.replace(/\s+/g, ' ');
      out.push(esc(inClassRow(node) ? digits(text) : all(text)));
    } else if (node.nodeType === 8) {
      out.push('<!---->');
    } else if (node.nodeType === 1) {
      out.push(open(node));
      if (!OPAQUE[node.tagName]) for (var c = node.firstChild; c; c = c.nextSibling) walk(c, out);
      out.push('</' + node.tagName.toLowerCase() + '>');
      if (node.tagName === 'TR') out.push('\n');
    }
  }
  var out = ['mfp-structure-v1'];
  var path = location.pathname.match(/^(?:\/([a-z]{2}))?\/food\/diary\/?$/);
  out.push('path-is-diary ' + (path ? '1' : '0'));
  out.push('path-language ' + (path && path[1] ? path[1] : '-'));
  out.push('address-has-date ' + (/[?&]date=/.test(location.search) ? '1' : '0'));
  var lang = document.documentElement.getAttribute('lang');
  out.push('document-language ' + (lang && /^[A-Za-z-]{2,10}$/.test(lang) ? lang : '-'));
  out.push('title ' + all(document.title));
  var days = document.querySelectorAll('input#date_selector');
  out.push('date-selectors ' + days.length);
  for (var d = 0; d < days.length; d++) out.push(open(days[d]));
  var headers = document.querySelectorAll('tr.meal_header');
  out.push('meal-headers ' + headers.length);
  var tables = [];
  for (var h = 0; h < headers.length; h++) {
    var table = headers[h].closest('table');
    if (table && tables.indexOf(table) < 0) tables.push(table);
  }
  out.push('tables ' + tables.length);
  for (var t = 0; t < tables.length; t++) {
    var chain = [];
    for (var el = tables[t].parentNode; el && el.nodeType === 1; el = el.parentNode) chain.push(open(el));
    out.push('ancestors ' + chain.join(' '));
    out.push('table-begin');
    var parts = [];
    walk(tables[t], parts);
    out.push(parts.join(''));
    out.push('table-end');
  }
  out.push('end');
  var answer = out.join('\n');
  return answer.length > MAX ? 'mfp-structure-v1\ntoo-long ' + answer.length + '\nend' : answer;
})()
