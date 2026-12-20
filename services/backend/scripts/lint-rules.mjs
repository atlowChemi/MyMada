export default {
  meta: { name: 'mymada' },
  rules: {
    'no-raw-d1': {
      meta: {
        type: 'problem',
        schema: [],
        messages: {
          raw: 'Use a Reylo query from src/queries/<feature>/ with .run() or batch() instead of raw D1.',
        },
      },
      create(context) {
        function definition(node) {
          for (let scope = context.sourceCode.getScope(node); scope; scope = scope.upper) {
            const variable = scope.set.get(node.name);
            if (variable) return variable.defs[0];
          }
        }
        function propertyName({ property: key, computed }) {
          if (!computed) return key.name;
          if (key.type === 'Identifier') {
            const binding = definition(key);
            if (binding?.parent?.kind !== 'const') return;
            key = binding.node.init;
          }
          if (key?.type === 'Literal') return key.value;
          if (key?.type === 'TemplateLiteral' && !key.expressions.length)
            return key.quasis[0].value.cooked;
        }
        // Oxlint JS plugins see syntax, not resolved types. Follow local D1 bindings.
        function isD1(node) {
          if (!node) return false;
          if (node.type === 'MemberExpression') return propertyName(node) === 'DB';
          if (node.type === 'CallExpression')
            return (
              node.callee.type === 'MemberExpression' && propertyName(node.callee) === 'withSession'
            );
          if (node.type === 'TSNonNullExpression' || node.type === 'ChainExpression')
            return isD1(node.expression);
          const binding = node.type === 'Identifier' ? definition(node) : undefined;
          const annotation = (binding?.name ?? node).typeAnnotation;
          const type = (annotation?.typeAnnotation ?? annotation)?.typeName?.name;
          if (type === 'D1Database' || type === 'D1DatabaseSession') return true;
          if (node.type === 'TSAsExpression') return isD1(node.expression);
          if (node.type !== 'Identifier') return false;
          if (binding?.name.parent.type === 'Property' && binding.name.parent.key.name === 'DB')
            return true;
          if (/^(db|database|d1|session)$/i.test(node.name)) return true;
          const init = binding?.node.init;
          return init && init.end < node.start && isD1(init);
        }
        function check(key, computed, receiver) {
          const name = propertyName({ property: key, computed });
          if (['prepare', 'batch', 'exec'].includes(name) && isD1(receiver)) {
            context.report({ node: key, messageId: 'raw' });
          }
        }
        return {
          MemberExpression(node) {
            check(node.property, node.computed, node.object);
          },
          ObjectPattern(node) {
            const receiver =
              node.parent.type === 'VariableDeclarator'
                ? node.parent.init
                : (node.parent.right ?? node);
            for (const property of node.properties) {
              if (property.type === 'Property') check(property.key, property.computed, receiver);
            }
          },
        };
      },
    },
    'no-positional-boolean-defaults': {
      meta: {
        type: 'suggestion',
        schema: [],
        messages: {
          namedOptions: 'Prefer named options over a positional boolean default.',
        },
      },
      create(context) {
        function check(node) {
          for (const parameter of node.params) {
            const param =
              parameter.type === 'TSParameterProperty' ? parameter.parameter : parameter;
            if (
              param.type === 'AssignmentPattern' &&
              param.left.type === 'Identifier' &&
              param.right.type === 'Literal' &&
              typeof param.right.value === 'boolean'
            ) {
              context.report({ node: param, messageId: 'namedOptions' });
            }
          }
        }
        return {
          FunctionDeclaration: check,
          FunctionExpression: check,
          ArrowFunctionExpression: check,
        };
      },
    },
  },
};
