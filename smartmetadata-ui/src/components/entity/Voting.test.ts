import { describe, expect, it } from "vitest";
import { mount } from "@vue/test-utils";
import { createI18n } from "vue-i18n";
import Voting from "./Voting.vue";

function mountVoting() {
  const i18n = createI18n({
    legacy: false,
    locale: "en-US",
    messages: {
      "en-US": {
        label: { "up-vote": "Up Vote", "down-vote": "Down Vote" },
      },
    },
  });
  return mount(Voting, {
    props: {
      currentUserId: "u1",
      votes: {
        upVotes: 3,
        downVotes: 1,
        upVoters: [{ id: "u1", name: "alice" }],
        downVoters: [],
      },
    },
    global: { plugins: [i18n] },
  });
}

describe("Voting", () => {
  it("renders official up/down StatItems and emits unVote when already voted up", async () => {
    const wrapper = mountVoting();
    expect(wrapper.get("[data-testid=\"up-vote-count\"]").text()).toBe("3");
    expect(wrapper.get("[data-testid=\"down-vote-count\"]").text()).toBe("1");
    await wrapper.get("[data-testid=\"up-vote-btn\"]").trigger("click");
    expect(wrapper.emitted("updateVote")?.[0]).toEqual(["unVoted"]);
    await wrapper.get("[data-testid=\"down-vote-btn\"]").trigger("click");
    expect(wrapper.emitted("updateVote")?.[1]).toEqual(["votedDown"]);
    wrapper.unmount();
  });
});
