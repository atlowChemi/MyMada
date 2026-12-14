export default {
  meta: { name: 'mymada' },
  rules: {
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
