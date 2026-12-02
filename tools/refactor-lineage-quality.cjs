// Reproducible source refactoring; the delivery contains normal readable JS/Vue only.
const { parse } = require('../frontend/node_modules/@babel/parser');
const traverse = require('../frontend/node_modules/@babel/traverse').default;
const generate = require('../frontend/node_modules/@babel/generator').default;
const t = require('../frontend/node_modules/@babel/types');
const prettier = require('../frontend/node_modules/prettier');

const ast = source => parse(source, { sourceType: 'module' });
const print = tree => generate(tree, { comments: true, jsescOption: { minimal: true } }).code;
const callStatement = (name, args) => t.expressionStatement(t.callExpression(t.identifier(name), args.map(t.identifier)));
const field = name => t.memberExpression(t.thisExpression(), t.identifier(name));

function splitGraphResponsibilities(factory) {
  const functions = factory.body.body;
  const find = name => functions.find(node => t.isFunctionDeclaration(node) && node.id.name === name);
  const draw = find('drawGraph');
  for (const [collection, name, args] of [
    ['edges', 'drawGraphEdges', ['data', 'positions', 'graphNodes', 'content']],
    ['nodes', 'drawGraphNodes', ['data', 'positions', 'content']],
  ]) {
    const index = draw.body.body.findLastIndex(node => t.isForOfStatement(node) &&
      t.isMemberExpression(node.right) && node.right.object.name === 'data' && node.right.property.name === collection);
    if (index < 0) throw Error('Review graph loop extraction: ' + collection);
    const [loop] = draw.body.body.splice(index, 1, callStatement(name, args));
    functions.push(t.functionDeclaration(t.identifier(name), args.map(t.identifier), t.blockStatement([loop])));
  }
  // Header/status rendering is independent of the asynchronous field and evidence loading.
  const select = find('selectNode');
  const start = select.body.body.findIndex(node => t.isVariableDeclaration(node) && node.declarations[0].id.name === 'chips');
  const end = select.body.body.findIndex((node, index) => index > start && t.isIfStatement(node) &&
    t.isBinaryExpression(node.test, { operator: '!==' }) && node.test.left.name === 'revision');
  if (start < 0 || end < 0) throw Error('Review node header extraction');
  const header = select.body.body.splice(start, end - start, callStatement('renderNodeHeader', ['node', 'box']));
  functions.push(t.functionDeclaration(t.identifier('renderNodeHeader'), ['node', 'box'].map(t.identifier), t.blockStatement(header)));

  const evidence = find('evidencePanel');
  const loop = evidence.body.body.find(node => t.isForOfStatement(node) && node.left.declarations?.[0].id.name === 'evidence');
  if (!loop || !t.isExpressionStatement(loop.body.body.at(-1))) throw Error('Review evidence card extraction');
  const card = loop.body.body.slice(0, -1);
  card.push(t.returnStatement(t.identifier('card')));
  functions.push(t.functionDeclaration(t.identifier('createEvidenceCard'), [t.identifier('evidence')], t.blockStatement(card)));
  loop.body = t.blockStatement([t.expressionStatement(t.callExpression(
    t.memberExpression(t.identifier('list'), t.identifier('append')),
    [t.callExpression(t.identifier('createEvidenceCard'), [t.identifier('evidence')])]))]);
}

function refactorViewer(source) {
  const tree = ast(source);
  let factoryPath;
  traverse(tree, { FunctionDeclaration(path) { if (path.node.id.name === 'createLineageViewer') factoryPath = path; } });
  if (!factoryPath) throw Error('Viewer factory missing');
  splitGraphResponsibilities(factoryPath.node);
  factoryPath.scope.crawl();
  factoryPath.scope.rename('$', 'findElement');
  const bindings = new Map(Object.entries(factoryPath.scope.bindings));
  // Convert only references to this factory's bindings, preserving nested local scopes.
  factoryPath.traverse({ Identifier(path) {
    const name = path.node.name;
    if (!bindings.has(name) || path.scope.getBinding(name) !== bindings.get(name)) return;
    const write = (path.parentPath.isAssignmentExpression() && path.key === 'left') ||
      (path.parentPath.isUpdateExpression() && path.key === 'argument');
    if (!path.isReferencedIdentifier() && !write) return;
    if (path.parentPath.isObjectProperty() && path.key === 'value') path.parent.shorthand = false;
    path.replaceWith(field(name));
    path.skip();
  } });

  const methods = [];
  const initializers = ['root', 'state', 'ui', 'getIdentity'].map(name =>
    t.expressionStatement(t.assignmentExpression('=', field(name), t.identifier(name))));
  initializers.push(t.expressionStatement(t.callExpression(field('bindMethods'), [])));
  const listeners = [];
  let facade;
  for (const statement of factoryPath.node.body.body) {
    if (t.isFunctionDeclaration(statement)) {
      methods.push(t.classMethod('method', statement.id, statement.params, statement.body, false, false, statement.generator, statement.async));
    } else if (t.isVariableDeclaration(statement)) {
      for (const declaration of statement.declarations) {
        if (!t.isIdentifier(declaration.id)) throw Error('Review destructured viewer state');
        const value = declaration.init;
        if (t.isArrowFunctionExpression(value) || t.isFunctionExpression(value)) {
          const body = t.isBlockStatement(value.body) ? value.body : t.blockStatement([t.returnStatement(value.body)]);
          methods.push(t.classMethod('method', declaration.id, value.params, body, false, false, value.generator, value.async));
        } else if (value) initializers.push(t.expressionStatement(t.assignmentExpression('=', field(declaration.id.name), value)));
      }
    } else if (t.isReturnStatement(statement)) facade = statement;
    else if (t.isExpressionStatement(statement)) listeners.push(statement);
    else throw Error('Unexpected viewer setup statement: ' + statement.type);
  }
  initializers.push(t.expressionStatement(t.callExpression(field('registerGraphListeners'), [])));
  methods.unshift(t.classMethod('constructor', t.identifier('constructor'), factoryPath.node.params, t.blockStatement(initializers)));
  const bind = ast(`function bindMethods() {
    for (const name of Object.getOwnPropertyNames(LineageTableController.prototype)) {
      if (name !== 'constructor') this[name] = this[name].bind(this);
    }
  }`).program.body[0];
  methods.push(t.classMethod('method', t.identifier('bindMethods'), [], bind.body));
  methods.push(t.classMethod('method', t.identifier('registerGraphListeners'), [], t.blockStatement(listeners)));
  methods.push(t.classMethod('method', t.identifier('publicApi'), [], t.blockStatement([facade])));
  const controller = t.classDeclaration(t.identifier('LineageTableController'), null, t.classBody(methods));
  const replacement = ast(`export function createLineageViewer(root, context, options) {
    return new LineageTableController(root, context, options).publicApi();
  }`).program.body[0];
  factoryPath.parentPath.replaceWithMultiple([controller, replacement]);
  return print(tree);
}

function splitImportResults(source) {
  const tree = ast(source);
  traverse(tree, { ClassDeclaration(path) {
    if (path.node.id.name !== 'LineageImportController') return;
    const follow = path.node.body.body.find(method => method.key.name === 'followJob');
    const loop = follow.body.body.find(t.isForStatement);
    for (const [status, name] of [['failed', 'showJobFailure'], ['succeeded', 'showJobSuccess']]) {
      const index = loop.body.body.findIndex(node => t.isIfStatement(node) &&
        t.isBinaryExpression(node.test, { operator: '===' }) && node.test.left.property?.name === 'status' && node.test.right.value === status);
      if (index < 0) throw Error('Review import result extraction: ' + status);
      const branch = loop.body.body[index];
      path.node.body.body.push(t.classMethod('method', t.identifier(name), [t.identifier('job')], branch.consequent));
      branch.consequent = t.blockStatement([t.returnStatement(t.callExpression(field(name), [t.identifier('job')]))]);
    }
  } });
  return print(tree);
}

function normalizeScript(source) {
  const tree = ast(source);
  traverse(tree, {
    Function(path) {
      const name = path.node.id?.name || path.node.key?.name;
      if (name === 'svg') {
        const last = path.node.params.at(-1);
        if (t.isIdentifier(last, { name: 'text' })) path.node.params[path.node.params.length - 1] = t.assignmentPattern(last, t.stringLiteral(''));
      }
    },
    IfStatement(path) {
      if (!t.isBlockStatement(path.node.consequent)) path.node.consequent = t.blockStatement([path.node.consequent]);
      if (path.node.alternate && !t.isBlockStatement(path.node.alternate) && !t.isIfStatement(path.node.alternate))
        path.node.alternate = t.blockStatement([path.node.alternate]);
    },
    'ForStatement|ForInStatement|ForOfStatement|WhileStatement|DoWhileStatement'(path) {
      if (!t.isBlockStatement(path.node.body)) path.node.body = t.blockStatement([path.node.body]);
    },
    EmptyStatement(path) { if (path.parentPath.isProgram() || path.parentPath.isBlockStatement()) path.remove(); },
    VariableDeclaration(path) {
      if (path.node.declarations.length > 1 && (path.parentPath.isProgram() || path.parentPath.isBlockStatement()))
        path.replaceWithMultiple(path.node.declarations.map(declaration => t.variableDeclaration(path.node.kind, [declaration])));
    },
  });
  return print(tree);
}

async function formatFile(file, content) {
  let source = content;
  if (file.endsWith('/controllers/table-viewer.js')) source = refactorViewer(source);
  if (file.endsWith('/controllers/import.js')) source = splitImportResults(source);
  if (file.endsWith('.js')) source = normalizeScript(source);
  if (file.endsWith('.vue')) source = source.replace(/(<script\b[^>]*>)([\s\S]*?)(<\/script>)/g,
    (_, open, script, close) => open + '\n' + normalizeScript(script) + '\n' + close);
  if (!/\.(js|vue|scss)$/.test(file)) return source;
  return prettier.format(source, { parser: file.endsWith('.vue') ? 'vue' : file.endsWith('.scss') ? 'scss' : 'babel',
    printWidth: 120, singleQuote: true, semi: true, trailingComma: 'all' });
}

module.exports = async function refactor(files) {
  const result = new Map();
  for (const [file, content] of files) result.set(file, await formatFile(file, content));
  return result;
};
module.exports.formatExample = (file, content) => formatFile(file, content);
