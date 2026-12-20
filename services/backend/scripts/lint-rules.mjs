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
        function check(key, computed, receiver) {
          const name =
            !computed && key.type === 'Identifier'
              ? key.name
              : key.type === 'Literal'
                ? key.value
                : key.type === 'TemplateLiteral' && !key.expressions.length
                  ? key.quasis[0].value.cooked
                  : null;
          if (name !== 'prepare' && name !== 'batch' && name !== 'exec') return;
          if (name === 'exec' && receiver?.regex) return;
          context.report({ node: key, messageId: 'raw' });
        }
        return {
          MemberExpression(node) {
            check(node.property, node.computed, node.object);
          },
          ObjectPattern(node) {
            for (const property of node.properties) {
              if (property.type === 'Property') check(property.key, property.computed);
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
