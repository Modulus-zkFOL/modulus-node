# The compiler's half of a box only its key moves, on the devnet.
#
# Run from a zkFOL checkout that has the signature facts (branch claude/contract-signed
# on zkFOL 0.5.0, claude/public-line on 0.7.0), after `mix deps.get` and
# `MIX_ENV=test mix compile`:
#
#   KEY=<64 hex> OUT=<dir> [FACTS=<4 numbers, comma separated>] \
#     MIX_ENV=test mix run <node>/devnet/owned.exs
#
# KEY is what the owner's key is known by, the Blake2b256 of its pay-to-public-key
# script, which `ModulusTx scripthash <address>` prints. The rule is the one
# `Examples.EContract.a_box_only_its_key_moves/0` builds: the box's whole value to
# output 0, and the key's signature.
#
# Without FACTS this writes what a box is locked with: rule.hex, descriptor.hex and
# commitment.hex, from a context made up here.
#
# With FACTS it writes those and proof.raw.hex, the proof as the prover wrote it. A
# spend carries its signature slot in front of that, which `ModulusTx own ... tx` puts
# there. FACTS are the node's own numbers for the transaction, presence first, as
# `ModulusTx own ... facts` prints them. If the rule does not hold at them there is no
# proof to write: the reason is printed and the exit code is 1.
alias Zkfol.{Contract, Pipeline, Refusal, Statement}

key = Base.decode16!(System.fetch_env!("KEY"), case: :mixed)
out = System.fetch_env!("OUT")
32 = byte_size(key)

{context, spending?} =
  case System.get_env("FACTS") do
    nil ->
      {[1_000_000_000, 1_000_000_000, 1], false}

    facts ->
      [1 | context] = facts |> String.split(",") |> Enum.map(&String.to_integer/1)
      {context, true}
  end

# The rule is written in the compiler's own surface, and that surface differs between
# the two lines: 0.5.0 names a relation where it opens it, `rel :owned do`, and 0.7.0
# names it by its clauses, `rel do`. So the text is put together for the checkout this
# runs in. The rule is the same one either way; its bytes are the line's.
Code.ensure_loaded!(Zkfol.Lang)

{opening, arity} =
  if macro_exported?(Zkfol.Lang, :rel, 2), do: {"rel :owned do", 2}, else: {"rel do", 1}

{owned, _bindings} =
  Code.eval_string("""
  import Zkfol.Lang, only: [rel: #{arity}]

  #{opening}
    owned(v, av, s) do
      av = v
      s = 1
    end
  end
  """)

written = fn name, bytes ->
  File.write!(Path.join(out, name), Base.encode16(bytes, case: :lower))
end

refused = fn refusal ->
  IO.puts(:stderr, "no spend: " <> Refusal.message(refusal))
  System.halt(1)
end

bindings = [v: {:value, :self}, av: {:value, {:output, 0}}, s: {:signed, key}]

with {:ok, statement, _trace} <-
       Pipeline.run(Pipeline.default(), %Statement{rels: [owned], args: context}),
     {:ok, contract} <- Contract.build(statement, bindings) do
  File.mkdir_p!(out)
  written.("rule.hex", contract.rule)
  written.("descriptor.hex", contract.descriptor)
  written.("commitment.hex", contract.commitment)
  if spending?, do: written.("proof.raw.hex", contract.proof)

  IO.puts(
    "commitment #{Base.encode16(contract.commitment, case: :lower)} " <>
      "rule #{byte_size(contract.rule)} B descriptor #{byte_size(contract.descriptor)} B" <>
      if(spending?,
        do:
          " proof #{byte_size(contract.proof)} B, proved in #{Float.round(contract.prove_ms, 1)} ms",
        else: ""
      )
  )
else
  {:error, _pass, refusal, _trace} -> refused.(refusal)
  {:error, refusal} -> refused.(refusal)
end
