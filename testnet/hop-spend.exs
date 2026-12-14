# The compiler's half of testnet/spend.sh and testnet/spend-v2.sh: a predicate, the
# statement of one answer to it, and a proof of that statement.
#
# Run from a zkFOL checkout, after `mix deps.get` and `MIX_ENV=test mix compile`:
#
#   OUT=<dir> [N=<count>] MIX_ENV=test mix run <node>/testnet/hop-spend.exs
#
# It writes the three files those scripts read, as `Zkfol.Spend.hex/1` spells them:
# commitment.hex, statement.hex and proof.hex. The predicate is `hop`, the one
# docs/testnet-run.md section 8 spent, at N hops, 64 unless told otherwise, with the
# count claimed, so the box is locked to that count and to no other.
#
# The bytes are the checkout's. A statement written by zkFOL 0.5.0 is version 1 and
# one written by 0.7.0 is version 2, and a chain's verifier reads one of the two.
alias Zkfol.{Pipeline, Spend, Statement}

out = System.fetch_env!("OUT")
hops = String.to_integer(System.get_env("N", "64"))

{:ok, statement, _trace} =
  Pipeline.run(Pipeline.default(), %Statement{rels: [Examples.EAl.hop_rel()], args: [hops]})

{:ok, spend} =
  Spend.build(Statement.pred(statement), Statement.witness(statement),
    claims: [{"n", 1, 2}],
    len: 2
  )

for {name, hex} <- Spend.hex(spend), do: File.write!(Path.join(out, "#{name}.hex"), hex)

IO.puts(
  "commitment #{Base.encode16(spend.commitment, case: :lower)} " <>
    "statement #{byte_size(spend.statement)} B, version #{:binary.at(spend.statement, 4)} " <>
    "proof #{byte_size(spend.proof)} B claims #{inspect(spend.claims)} backend #{spend.backend}"
)
